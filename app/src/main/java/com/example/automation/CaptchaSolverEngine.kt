package com.example.automation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class CaptchaSolverEngine private constructor(private val appContext: Context) {

    enum class PostSolveAction {
        WAIT_DYNAMIC,
        VERIFY,
        RELOAD
    }

    data class TileBitmapInput(
        val tileIndex: Int,
        val bitmap: Bitmap
    )

    data class SolveResult(
        val targetClass: String,
        val gridCols: Int,
        val selectedTileIndices: List<Int>,
        val action: PostSolveAction,
        val scoresDebug: String = ""
    )

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = ConcurrentHashMap<String, OrtSession>()
    private val loadMutex = Mutex()

    private suspend fun getSession(modelKey: String): OrtSession? {
        sessions[modelKey]?.let { return it }
        return loadMutex.withLock {
            sessions[modelKey]?.let { return@withLock it }
            val assetPath = "models/$modelKey.ort"
            val bytes = runCatching {
                appContext.assets.open(assetPath).use { it.readBytes() }
            }.getOrNull() ?: return@withLock null
            val session = runCatching {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                env.createSession(bytes, opts)
            }.getOrNull() ?: return@withLock null
            sessions[modelKey] = session
            session
        }
    }

    suspend fun solveChallenge(
        promptText: String,
        gridCount: Int,
        isDynamic: Boolean,
        fullImageBase64: String?,
        tileImagesBase64: Map<Int, String>
    ): SolveResult = withContext(Dispatchers.Default) {
        val gridCols = if (gridCount == 16) 4 else 3
        val mapped = resolveTargetClass(promptText)
        val targetClass = mapped.first
        val allowAnyVehicle = mapped.second

        if (targetClass == null) {
            return@withContext SolveResult(
                targetClass = "unknown",
                gridCols = gridCols,
                selectedTileIndices = emptyList(),
                action = PostSolveAction.RELOAD,
                scoresDebug = "unsupported prompt: $promptText"
            )
        }

        val fullBitmap = fullImageBase64?.let { decodeDataUrlBitmap(it) }
        val decodedTiles = tileImagesBase64.mapNotNull { (idx, dataUrl) ->
            decodeDataUrlBitmap(dataUrl)?.let { bmp -> idx to bmp }
        }.toMap()

        try {
            if (gridCols == 3 && targetClass in CLASSIFIER_MODELS) {
                val tileInputs: List<TileBitmapInput> = when {
                    fullBitmap != null -> sliceGridBitmap(fullBitmap, 3, 3)
                    decodedTiles.isNotEmpty() -> decodedTiles.entries
                        .sortedBy { it.key }
                        .map { TileBitmapInput(it.key, it.value) }
                    else -> emptyList()
                }
                if (tileInputs.isEmpty()) {
                    return@withContext SolveResult(
                        targetClass = targetClass,
                        gridCols = 3,
                        selectedTileIndices = emptyList(),
                        action = PostSolveAction.RELOAD,
                        scoresDebug = "no tile bitmaps"
                    )
                }

                val session = getSession(targetClass)
                if (session != null) {
                    val scores = LinkedHashMap<Int, Float>(tileInputs.size)
                    for (tile in tileInputs) {
                        scores[tile.tileIndex] = classifyTile224(session, tile.bitmap)
                    }
                    val sorted = scores.entries.sortedByDescending { it.value }
                    val picked = select3x3Indices(sorted, tileInputs.size)
                    val action = when {
                        isDynamic && picked.isNotEmpty() -> PostSolveAction.WAIT_DYNAMIC
                        else -> PostSolveAction.VERIFY
                    }
                    val dbg = sorted.take(4).joinToString(",") { "${it.key}:${"%.2f".format(it.value)}" }
                    return@withContext SolveResult(
                        targetClass = targetClass,
                        gridCols = 3,
                        selectedTileIndices = picked,
                        action = action,
                        scoresDebug = dbg
                    )
                }
            }

            // 4x4 grid OR 3x3 fallback for classes handled by yolov5-seg.ort (bridge, chimney, mountain_or_hill, palm_tree, stair, taxi, tractor, parking_meter)
            val segBitmap = fullBitmap ?: stitchGridIfComplete(decodedTiles, gridCols)
            if (segBitmap == null) {
                return@withContext SolveResult(
                    targetClass = targetClass,
                    gridCols = gridCols,
                    selectedTileIndices = emptyList(),
                    action = PostSolveAction.RELOAD,
                    scoresDebug = "missing full grid bitmap"
                )
            }

            val yoloMatched = solveWithYoloSeg(
                bitmap = segBitmap,
                targetClass = targetClass,
                allowAnyVehicle = allowAnyVehicle,
                gridCols = gridCols
            )
            val action = when {
                gridCols == 3 && isDynamic && yoloMatched.isNotEmpty() -> PostSolveAction.WAIT_DYNAMIC
                gridCols == 3 -> PostSolveAction.VERIFY
                yoloMatched.isNotEmpty() -> PostSolveAction.VERIFY
                else -> PostSolveAction.RELOAD
            }
            return@withContext SolveResult(
                targetClass = targetClass,
                gridCols = gridCols,
                selectedTileIndices = yoloMatched,
                action = action,
                scoresDebug = "yolo_seg(${yoloMatched.size})"
            )
        } finally {
            fullBitmap?.recycle()
            decodedTiles.values.forEach { it.recycle() }
        }
    }

    private fun select3x3Indices(
        sortedScores: List<Map.Entry<Int, Float>>,
        tileCount: Int
    ): List<Int> {
        var selected = sortedScores.filter { it.value > 0.70f }.map { it.key }
        if (tileCount == 9) {
            if (selected.size !in 3..4 && sortedScores.size >= 3) {
                selected = if (sortedScores.size > 3 && (sortedScores[2].value - sortedScores[3].value) < 0.025f) {
                    sortedScores.take(4).map { it.key }
                } else {
                    sortedScores.take(3).map { it.key }
                }
            }
        } else {
            if (selected.isEmpty() && tileCount in 3..4) {
                selected = sortedScores.filter { it.value > 0.60f }.map { it.key }
            }
        }
        return selected.sorted()
    }

    private fun classifyTile224(session: OrtSession, bitmap: Bitmap): Float {
        val inputSize = 224
        val buffer = bitmapToNchwFloatBuffer(bitmap, inputSize, imageNetNormalize = true)
        val inputName = session.inputNames.firstOrNull() ?: "input"
        val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        OnnxTensor.createTensor(env, buffer, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val logits = flattenFloats(results[0].value)
                if (logits.size >= 2) {
                    val maxL = max(logits[0], logits[1])
                    val e0 = exp((logits[0] - maxL).toDouble())
                    val e1 = exp((logits[1] - maxL).toDouble())
                    return (e1 / (e0 + e1)).toFloat()
                }
                return logits.firstOrNull() ?: 0f
            }
        }
    }

    private suspend fun solveWithYoloSeg(
        bitmap: Bitmap,
        targetClass: String,
        allowAnyVehicle: Boolean,
        gridCols: Int
    ): List<Int> {
        val segSession = getSession("yolov5-seg") ?: return emptyList()
        val nmsSession = getSession("nms-yolov5-det") ?: return emptyList()
        val maskSession = getSession("mask-yolov5-seg")

        val inputSize = 320
        val imgBuffer = bitmapToNchwFloatBuffer(bitmap, inputSize, imageNetNormalize = false)
        val imgShape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())

        return OnnxTensor.createTensor(env, imgBuffer, imgShape).use { imgTensor ->
            val segInputName = segSession.inputNames.firstOrNull() ?: "images"
            segSession.run(mapOf(segInputName to imgTensor)).use { segOut ->
                val output0Val = segOut["output0"].orElse(segOut[0])
                val output1Val = segOut["output1"].orElse(segOut[1])

                val output0Info = (output0Val as? OnnxTensor)?.info?.shape ?: return emptyList()
                val detStride = output0Info.lastOrNull()?.toInt() ?: return emptyList()
                if (detStride < 5 + YOLO_CLASSES.size) return emptyList()

                val flatDet = flattenFloats(output0Val.value)
                val numDets = flatDet.size / detStride
                if (numDets <= 0) return emptyList()

                val detTensorForNms = OnnxTensor.createTensor(env, FloatBuffer.wrap(flatDet), output0Info)
                val cfgTensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(floatArrayOf(10f, 0.25f, 0.10f)),
                    longArrayOf(3L)
                )

                val keptIndices = try {
                    detTensorForNms.use { dT ->
                        cfgTensor.use { cT ->
                            nmsSession.run(mapOf("detection" to dT, "config" to cT)).use { nmsOut ->
                                flattenInts(nmsOut[0].value)
                            }
                        }
                    }
                } catch (_: Throwable) {
                    emptyList()
                }

                if (keptIndices.isEmpty()) return emptyList()

                val cellW = inputSize.toFloat() / gridCols
                val cellH = inputSize.toFloat() / gridCols
                val cellArea = cellW * cellH
                val marked = linkedSetOf<Int>()
                val numClasses = YOLO_CLASSES.size
                val coverageThreshold = if (gridCols == 4) 0.10f else 0.08f

                for (detIdx in keptIndices) {
                    if (detIdx < 0 || detIdx >= numDets) continue
                    val offset = detIdx * detStride

                    var bestClassIdx = 0
                    var bestScore = Float.NEGATIVE_INFINITY
                    for (c in 0 until numClasses) {
                        val s = flatDet[offset + 5 + c]
                        if (s > bestScore) {
                            bestScore = s
                            bestClassIdx = c
                        }
                    }
                    val detClass = YOLO_CLASSES[bestClassIdx]
                    val matchesTarget = if (allowAnyVehicle) {
                        detClass == "car" || detClass == "bus" || detClass == "taxi" || detClass == "motorcycle"
                    } else {
                        detClass == targetClass
                    }
                    if (!matchesTarget) continue

                    val cx = flatDet[offset]
                    val cy = flatDet[offset + 1]
                    val bw = flatDet[offset + 2]
                    val bh = flatDet[offset + 3]
                    val x = (cx - 0.5f * bw).coerceIn(0f, inputSize.toFloat())
                    val y = (cy - 0.5f * bh).coerceIn(0f, inputSize.toFloat())
                    val w = min(bw, inputSize.toFloat() - x).coerceAtLeast(0f)
                    val h = min(bh, inputSize.toFloat() - y).coerceAtLeast(0f)
                    if (w <= 1f || h <= 1f) continue

                    var maskHandled = false
                    if (maskSession != null && output1Val is OnnxTensor && detStride > 5 + numClasses) {
                        val maskCoeffsCount = detStride - (5 + numClasses)
                        val detRow = FloatArray(4 + maskCoeffsCount)
                        detRow[0] = x
                        detRow[1] = y
                        detRow[2] = w
                        detRow[3] = h
                        for (m in 0 until maskCoeffsCount) {
                            detRow[4 + m] = flatDet[offset + 5 + numClasses + m]
                        }
                        val maskCfg = floatArrayOf(
                            inputSize.toFloat(), x, y, w, h,
                            255f, 55f, 199f, 120f
                        )
                        val maskFlat = runMaskInference(maskSession, detRow, output1Val, maskCfg)
                        if (maskFlat != null && maskFlat.size >= inputSize * inputSize * 4) {
                            maskHandled = true
                            val cellCounts = IntArray(gridCols * gridCols)
                            for (py in 0 until inputSize) {
                                val r = (py / cellH).toInt().coerceIn(0, gridCols - 1)
                                val rowBase = py * inputSize * 4
                                for (px in 0 until inputSize) {
                                    val alpha = maskFlat[rowBase + px * 4 + 3]
                                    if (alpha > 0) {
                                        val c = (px / cellW).toInt().coerceIn(0, gridCols - 1)
                                        cellCounts[r * gridCols + c]++
                                    }
                                }
                            }
                            for (idx in cellCounts.indices) {
                                if (cellCounts[idx] / cellArea > coverageThreshold) {
                                    marked.add(idx)
                                }
                            }
                        }
                    }

                    if (!maskHandled) {
                        val boxRect = RectF(x, y, x + w, y + h)
                        for (r in 0 until gridCols) {
                            for (c in 0 until gridCols) {
                                val cellRect = RectF(c * cellW, r * cellH, (c + 1) * cellW, (r + 1) * cellH)
                                val ix = max(0f, min(boxRect.right, cellRect.right) - max(boxRect.left, cellRect.left))
                                val iy = max(0f, min(boxRect.bottom, cellRect.bottom) - max(boxRect.top, cellRect.top))
                                if ((ix * iy) / cellArea > coverageThreshold) {
                                    marked.add(r * gridCols + c)
                                }
                            }
                        }
                    }
                }
                marked.toList().sorted()
            }
        }
    }

    private fun runMaskInference(
        maskSession: OrtSession,
        detRow: FloatArray,
        maskProtoTensor: OnnxTensor,
        cfgArr: FloatArray
    ): IntArray? {
        val protoInfo = maskProtoTensor.info.shape
        val protoFloats = flattenFloats(maskProtoTensor.value)
        val detShapes = listOf(
            longArrayOf(detRow.size.toLong()),
            longArrayOf(1L, detRow.size.toLong())
        )
        for (dShape in detShapes) {
            val res = runCatching {
                OnnxTensor.createTensor(env, FloatBuffer.wrap(detRow), dShape).use { dT ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(protoFloats), protoInfo).use { mT ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(cfgArr), longArrayOf(cfgArr.size.toLong())).use { cT ->
                            maskSession.run(mapOf("detection" to dT, "mask" to mT, "config" to cT)).use { out ->
                                flattenRgbaInts(out[0].value)
                            }
                        }
                    }
                }
            }.getOrNull()
            if (res != null && res.isNotEmpty()) return res
        }
        return null
    }

    private fun sliceGridBitmap(bitmap: Bitmap, rows: Int, cols: Int): List<TileBitmapInput> {
        val cellW = bitmap.width / cols
        val cellH = bitmap.height / rows
        if (cellW <= 0 || cellH <= 0) return emptyList()
        val out = ArrayList<TileBitmapInput>(rows * cols)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val x = c * cellW
                val y = r * cellH
                val w = if (c == cols - 1) bitmap.width - x else cellW
                val h = if (r == rows - 1) bitmap.height - y else cellH
                val crop = Bitmap.createBitmap(bitmap, x, y, w, h)
                out.add(TileBitmapInput(r * cols + c, crop))
            }
        }
        return out
    }

    private fun stitchGridIfComplete(tiles: Map<Int, Bitmap>, gridCols: Int): Bitmap? {
        val total = gridCols * gridCols
        if (tiles.size < total) return null
        val sample = tiles[0] ?: return null
        val cellW = sample.width.coerceAtLeast(100)
        val cellH = sample.height.coerceAtLeast(100)
        val full = Bitmap.createBitmap(cellW * gridCols, cellH * gridCols, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(full)
        for (idx in 0 until total) {
            val tileBmp = tiles[idx] ?: continue
            val r = idx / gridCols
            val c = idx % gridCols
            val dst = Rect(c * cellW, r * cellH, (c + 1) * cellW, (r + 1) * cellH)
            canvas.drawBitmap(tileBmp, null, dst, null)
        }
        return full
    }

    private fun bitmapToNchwFloatBuffer(
        bitmap: Bitmap,
        inputSize: Int,
        imageNetNormalize: Boolean
    ): FloatBuffer {
        val resized = if (bitmap.width == inputSize && bitmap.height == inputSize) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        }
        val channelSize = inputSize * inputSize
        val pixels = IntArray(channelSize)
        resized.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        if (resized !== bitmap) {
            resized.recycle()
        }

        val arr = FloatArray(3 * channelSize)
        if (imageNetNormalize) {
            for (i in 0 until channelSize) {
                val p = pixels[i]
                val r = ((p ushr 16) and 0xFF) / 255.0f
                val g = ((p ushr 8) and 0xFF) / 255.0f
                val b = (p and 0xFF) / 255.0f
                arr[i] = (r - 0.485f) / 0.229f
                arr[channelSize + i] = (g - 0.456f) / 0.224f
                arr[2 * channelSize + i] = (b - 0.406f) / 0.225f
            }
        } else {
            for (i in 0 until channelSize) {
                val p = pixels[i]
                arr[i] = ((p ushr 16) and 0xFF) / 255.0f
                arr[channelSize + i] = ((p ushr 8) and 0xFF) / 255.0f
                arr[2 * channelSize + i] = (p and 0xFF) / 255.0f
            }
        }
        return FloatBuffer.wrap(arr)
    }

    private fun decodeDataUrlBitmap(dataUrl: String): Bitmap? {
        val b64 = dataUrl.substringAfter("base64,", dataUrl).trim()
        if (b64.isEmpty()) return null
        return runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    private fun flattenFloats(value: Any?): FloatArray {
        val out = ArrayList<Float>(1024)
        fun walk(v: Any?) {
            when (v) {
                null -> Unit
                is FloatArray -> for (f in v) out.add(f)
                is DoubleArray -> for (d in v) out.add(d.toFloat())
                is IntArray -> for (i in v) out.add(i.toFloat())
                is LongArray -> for (l in v) out.add(l.toFloat())
                is ByteArray -> for (b in v) out.add((b.toInt() and 0xFF).toFloat())
                is Array<*> -> for (item in v) walk(item)
                is Number -> out.add(v.toFloat())
            }
        }
        walk(value)
        return out.toFloatArray()
    }

    private fun flattenInts(value: Any?): List<Int> {
        val out = ArrayList<Int>(32)
        fun walk(v: Any?) {
            when (v) {
                null -> Unit
                is IntArray -> for (i in v) out.add(i)
                is LongArray -> for (l in v) out.add(l.toInt())
                is FloatArray -> for (f in v) out.add(floor(f.toDouble()).toInt())
                is DoubleArray -> for (d in v) out.add(floor(d).toInt())
                is Array<*> -> for (item in v) walk(item)
                is Number -> out.add(v.toInt())
            }
        }
        walk(value)
        return out
    }

    private fun flattenRgbaInts(value: Any?): IntArray {
        val out = ArrayList<Int>(320 * 320 * 4)
        fun walk(v: Any?) {
            when (v) {
                null -> Unit
                is ByteArray -> for (b in v) out.add(b.toInt() and 0xFF)
                is IntArray -> for (i in v) out.add(i)
                is FloatArray -> for (f in v) out.add(f.toInt())
                is Array<*> -> for (item in v) walk(item)
                is Number -> out.add(v.toInt())
            }
        }
        walk(value)
        return out.toIntArray()
    }

    companion object {
        @Volatile
        private var instance: CaptchaSolverEngine? = null

        fun getInstance(context: Context): CaptchaSolverEngine {
            return instance ?: synchronized(this) {
                instance ?: CaptchaSolverEngine(context.applicationContext).also { instance = it }
            }
        }

        private val CLASSIFIER_MODELS = setOf(
            "bicycle",
            "bus",
            "car",
            "crosswalk",
            "fire_hydrant",
            "motorcycle",
            "traffic_light"
        )

        private val YOLO_CLASSES = listOf(
            "bicycle",
            "bridge",
            "bus",
            "car",
            "chimney",
            "crosswalk",
            "fire_hydrant",
            "motorcycle",
            "mountain_or_hill",
            "palm_tree",
            "parking_meter",
            "stair",
            "taxi",
            "tractor",
            "traffic_light"
        )

        private val PROMPT_KEYWORDS: List<Pair<String, String>> = listOf(
            // English multi-word phrases first (longest match priority)
            "pedestrian crossing" to "crosswalk",
            "zebra crossing" to "crosswalk",
            "traffic lights" to "traffic_light",
            "traffic light" to "traffic_light",
            "fire hydrants" to "fire_hydrant",
            "fire hydrant" to "fire_hydrant",
            "parking meters" to "parking_meter",
            "parking meter" to "parking_meter",
            "mountains or hills" to "mountain_or_hill",
            "mountain or hill" to "mountain_or_hill",
            "palm trees" to "palm_tree",
            "palm tree" to "palm_tree",
            "motorcycles" to "motorcycle",
            "motorcycle" to "motorcycle",
            "motorbikes" to "motorcycle",
            "motorbike" to "motorcycle",
            "crosswalks" to "crosswalk",
            "crosswalk" to "crosswalk",
            "stoplights" to "traffic_light",
            "stoplight" to "traffic_light",
            "staircases" to "stair",
            "staircase" to "stair",
            "bicycles" to "bicycle",
            "bicycle" to "bicycle",
            "vehicles" to "car",
            "vehicle" to "car",
            "chimneys" to "chimney",
            "chimney" to "chimney",
            "hydrants" to "fire_hydrant",
            "hydrant" to "fire_hydrant",
            "mountains" to "mountain_or_hill",
            "mountain" to "mountain_or_hill",
            "tractors" to "tractor",
            "tractor" to "tractor",
            "bridges" to "bridge",
            "bridge" to "bridge",
            "busses" to "bus",
            "buses" to "bus",
            "bus" to "bus",
            "stairs" to "stair",
            "stair" to "stair",
            "taxis" to "taxi",
            "taxi" to "taxi",
            "cabs" to "taxi",
            "cab" to "taxi",
            "cars" to "car",
            "car" to "car",
            "bikes" to "bicycle",
            "bike" to "bicycle",
            "hills" to "mountain_or_hill",
            "hill" to "mountain_or_hill",
            // Bengali fallback keywords in case Google renders localized prompt
            "ট্রাফিক লাইট" to "traffic_light",
            "ফায়ার হাইড্র্যান্ট" to "fire_hydrant",
            "মোটরসাইকেল" to "motorcycle",
            "বাইসাইকেল" to "bicycle",
            "সাইকেল" to "bicycle",
            "ক্রসওয়াক" to "crosswalk",
            "জেব্রা ক্রসিং" to "crosswalk",
            "পার্কিং মিটার" to "parking_meter",
            "তালগাছ" to "palm_tree",
            "পাম গাছ" to "palm_tree",
            "ট্রাক্টর" to "tractor",
            "ট্যাক্সি" to "taxi",
            "চিমনি" to "chimney",
            "পাহাড়" to "mountain_or_hill",
            "সিঁড়ি" to "stair",
            "সেতু" to "bridge",
            "গাড়ি" to "car",
            "বাস" to "bus"
        )

        fun resolveTargetClass(rawPrompt: String): Pair<String?, Boolean> {
            val cleaned = rawPrompt
                .lowercase()
                .replace(Regex("\\s+"), " ")
                .trim()
            val isVehicle = cleaned.contains("vehicle")
            for ((keyword, className) in PROMPT_KEYWORDS) {
                if (cleaned.contains(keyword)) {
                    return className to isVehicle
                }
            }
            return null to false
        }
    }
}

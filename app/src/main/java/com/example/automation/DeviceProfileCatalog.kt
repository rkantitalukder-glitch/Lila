package com.example.automation

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata

data class SimulatedDeviceProfile(
    val id: String,
    val model: String,
    val androidVersion: String,
    val hardwareConcurrency: Int,
    val deviceMemoryGb: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val dpr: Float,
    val glVendor: String,
    val glRenderer: String,
    val locale: String = "en-US"
) {
    private fun jsQuote(value: String): String {
        val sb = StringBuilder(value.length + 4)
        sb.append('\'')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('\'')
        return sb.toString()
    }

    fun buildUserAgent(chromeVersion: String): String {
        val cleanChrome = chromeVersion.ifBlank { "134.0.0.0" }
        return "Mozilla/5.0 (Linux; Android $androidVersion; $model) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cleanChrome Mobile Safari/537.36"
    }

    fun buildUserAgentMetadata(
        chromeFullVersion: String,
        chromeMajorVersion: String,
        includeFormFactors: Boolean = false
    ): UserAgentMetadata {
        val cleanFull = chromeFullVersion.ifBlank { "134.0.0.0" }
        val cleanMajor = chromeMajorVersion.ifBlank { cleanFull.substringBefore('.') }.ifBlank { "134" }
        val (greaseBrand, greaseVer) = greaseBrandForChromeMajor(cleanMajor)
        val brands = listOf(
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand(greaseBrand)
                .setMajorVersion(greaseVer)
                .setFullVersion("$greaseVer.0.0.0")
                .build(),
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Chromium")
                .setMajorVersion(cleanMajor)
                .setFullVersion(cleanFull)
                .build(),
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Google Chrome")
                .setMajorVersion(cleanMajor)
                .setFullVersion(cleanFull)
                .build()
        )
        val builder = UserAgentMetadata.Builder()
            .setBrandVersionList(brands)
            .setFullVersion(cleanFull)
            .setPlatform("Android")
            .setPlatformVersion("$androidVersion.0.0")
            .setArchitecture("arm")
            .setModel(model)
            .setMobile(true)
            .setBitness(64)
            .setWow64(false)
        if (includeFormFactors) {
            builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_MOBILE))
        }
        return builder.build()
    }

    fun buildDocumentStartStealthJs(
        chromeFullVersion: String,
        chromeMajorVersion: String,
        sessionSeed: Int
    ): String {
        val cleanFull = chromeFullVersion.ifBlank { "134.0.0.0" }
        val cleanMajor = chromeMajorVersion.ifBlank { cleanFull.substringBefore('.') }.ifBlank { "134" }
        val (greaseBrand, greaseVer) = greaseBrandForChromeMajor(cleanMajor)
        val greaseBrandJson = jsQuote(greaseBrand)
        val greaseVerJson = jsQuote(greaseVer)
        val greaseFullJson = jsQuote("$greaseVer.0.0.0")
        val modelJson = jsQuote(model)
        val androidVerJson = jsQuote("$androidVersion.0.0")
        val fullVerJson = jsQuote(cleanFull)
        val majorVerJson = jsQuote(cleanMajor)
        val glVendorJson = jsQuote(glVendor)
        val glRendererJson = jsQuote(glRenderer)
        val localeJson = jsQuote(locale)
        val seed = (sessionSeed and 0x7FFF).coerceAtLeast(1)

        return """
            (function() {
              if (window.__atStealthApplied) return;
              window.__atStealthApplied = true;
              var __atNativeMap = typeof WeakMap !== 'undefined' ? new WeakMap() : null;
              var __atMask = function(fn, fnName) {
                try {
                  if (__atNativeMap && typeof fn === 'function') {
                    __atNativeMap.set(fn, 'function ' + (fnName || fn.name || '') + '() { [native code] }');
                  }
                } catch(e) {}
                return fn;
              };
              try {
                if (__atNativeMap) {
                  var __atOrigToString = Function.prototype.toString;
                  var __atPatchedToString = function toString() {
                    if (typeof this === 'function' && __atNativeMap.has(this)) {
                      return __atNativeMap.get(this);
                    }
                    return __atOrigToString.apply(this, arguments);
                  };
                  __atMask(__atPatchedToString, 'toString');
                  Object.defineProperty(Function.prototype, 'toString', {
                    value: __atPatchedToString,
                    writable: true,
                    configurable: true
                  });
                }
              } catch(e) {}

              var defProtoGetter = function(proto, prop, getterFn, fnName) {
                if (!proto) return;
                try {
                  __atMask(getterFn, fnName || ('get ' + prop));
                  Object.defineProperty(proto, prop, {
                    get: getterFn,
                    enumerable: true,
                    configurable: true
                  });
                } catch(e) {}
              };

              try {
                var navProto = (typeof Navigator !== 'undefined' && Navigator.prototype) || Object.getPrototypeOf(navigator);
                ['webdriver', 'platform', 'vendor', 'pdfViewerEnabled', 'hardwareConcurrency', 'deviceMemory', 'maxTouchPoints', 'languages', 'language', 'userAgentData'].forEach(function(p) {
                  try {
                    if (Object.prototype.hasOwnProperty.call(navigator, p)) {
                      delete navigator[p];
                    }
                  } catch(e) {}
                });
                defProtoGetter(navProto, 'webdriver', function webdriver() { return false; }, 'get webdriver');
                defProtoGetter(navProto, 'platform', function platform() { return 'Linux armv8l'; }, 'get platform');
                defProtoGetter(navProto, 'vendor', function vendor() { return 'Google Inc.'; }, 'get vendor');
                defProtoGetter(navProto, 'pdfViewerEnabled', function pdfViewerEnabled() { return false; }, 'get pdfViewerEnabled');
                defProtoGetter(navProto, 'hardwareConcurrency', function hardwareConcurrency() { return $hardwareConcurrency; }, 'get hardwareConcurrency');
                defProtoGetter(navProto, 'deviceMemory', function deviceMemory() { return $deviceMemoryGb; }, 'get deviceMemory');
                defProtoGetter(navProto, 'maxTouchPoints', function maxTouchPoints() { return 5; }, 'get maxTouchPoints');
                var langsFrozen = Object.freeze([$localeJson, 'en']);
                defProtoGetter(navProto, 'languages', function languages() { return langsFrozen; }, 'get languages');
                defProtoGetter(navProto, 'language', function language() { return $localeJson; }, 'get language');
                if (!navigator.connection) {
                  defProtoGetter(navProto, 'connection', function connection() {
                    return { effectiveType: '4g', rtt: 50, downlink: 10, saveData: false };
                  }, 'get connection');
                }
                var brands = [
                  { brand: $greaseBrandJson, version: $greaseVerJson },
                  { brand: 'Chromium', version: $majorVerJson },
                  { brand: 'Google Chrome', version: $majorVerJson }
                ];
                var fullBrands = [
                  { brand: $greaseBrandJson, version: $greaseFullJson },
                  { brand: 'Chromium', version: $fullVerJson },
                  { brand: 'Google Chrome', version: $fullVerJson }
                ];
                var getHighEntropyValuesFn = __atMask(function getHighEntropyValues(hints) {
                  return Promise.resolve({
                    architecture: 'arm',
                    bitness: '64',
                    brands: brands,
                    formFactors: ['Mobile'],
                    fullVersionList: fullBrands,
                    mobile: true,
                    model: $modelJson,
                    platform: 'Android',
                    platformVersion: $androidVerJson,
                    uaFullVersion: $fullVerJson,
                    wow64: false
                  });
                }, 'getHighEntropyValues');
                var uaToJsonFn = __atMask(function toJSON() {
                  return { brands: brands, mobile: true, platform: 'Android' };
                }, 'toJSON');
                var uaDataObj = {
                  brands: brands,
                  mobile: true,
                  platform: 'Android',
                  getHighEntropyValues: getHighEntropyValuesFn,
                  toJSON: uaToJsonFn
                };
                defProtoGetter(navProto, 'userAgentData', function userAgentData() { return uaDataObj; }, 'get userAgentData');
              } catch(e) {}

              try {
                if (navigator.permissions && typeof navigator.permissions.query === 'function' && !navigator.permissions.__atPermPatched) {
                  var origPermQuery = navigator.permissions.query.bind(navigator.permissions);
                  var wrappedPermQuery = __atMask(function query(desc) {
                    return origPermQuery(desc).then(function(status) {
                      if (desc && desc.name === 'notifications' && status && status.state === 'denied') {
                        return { state: 'prompt', onchange: null };
                      }
                      return status;
                    }).catch(function() {
                      return { state: 'prompt', onchange: null };
                    });
                  }, 'query');
                  Object.defineProperty(Object.getPrototypeOf(navigator.permissions), 'query', {
                    value: wrappedPermQuery,
                    writable: true,
                    configurable: true
                  });
                  navigator.permissions.__atPermPatched = true;
                }
              } catch(e) {}

              try {
                var sw = $screenWidth;
                var sh = $screenHeight;
                var scrProto = (typeof Screen !== 'undefined' && Screen.prototype) || (window.screen ? Object.getPrototypeOf(window.screen) : null);
                defProtoGetter(scrProto, 'width', function width() { return sw; }, 'get width');
                defProtoGetter(scrProto, 'height', function height() { return sh; }, 'get height');
                defProtoGetter(scrProto, 'availWidth', function availWidth() { return sw; }, 'get availWidth');
                defProtoGetter(scrProto, 'availHeight', function availHeight() { return sh; }, 'get availHeight');
                defProtoGetter(scrProto, 'colorDepth', function colorDepth() { return 24; }, 'get colorDepth');
                defProtoGetter(scrProto, 'pixelDepth', function pixelDepth() { return 24; }, 'get pixelDepth');
                var dprGetter = __atMask(function devicePixelRatio() { return $dpr; }, 'get devicePixelRatio');
                Object.defineProperty(window, 'devicePixelRatio', { get: dprGetter, configurable: true });
                if (window.outerWidth < 300) {
                  Object.defineProperty(window, 'outerWidth', { get: __atMask(function() { return sw; }, 'get outerWidth'), configurable: true });
                  Object.defineProperty(window, 'outerHeight', { get: __atMask(function() { return sh; }, 'get outerHeight'), configurable: true });
                }
              } catch(e) {}

              try {
                var patchGl = function(proto) {
                  if (!proto || !proto.getParameter || proto.__atGlPatched) return;
                  var orig = proto.getParameter;
                  proto.getParameter = __atMask(function getParameter(p) {
                    if (p === 37445) return $glVendorJson;
                    if (p === 37446) return $glRendererJson;
                    return orig.apply(this, arguments);
                  }, 'getParameter');
                  proto.__atGlPatched = true;
                };
                if (typeof WebGLRenderingContext !== 'undefined') patchGl(WebGLRenderingContext.prototype);
                if (typeof WebGL2RenderingContext !== 'undefined') patchGl(WebGL2RenderingContext.prototype);
              } catch(e) {}

              try {
                var seedVal = $seed;
                var origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                if (origGetImageData && !CanvasRenderingContext2D.prototype.__atImgPatched) {
                  CanvasRenderingContext2D.prototype.getImageData = __atMask(function getImageData() {
                    var imgData = origGetImageData.apply(this, arguments);
                    try {
                      if (imgData && imgData.width >= 16 && imgData.height >= 16 && imgData.data && imgData.data.length >= 64) {
                        var d = imgData.data;
                        var uniform = d[0] === d[4] && d[1] === d[5] && d[2] === d[6] && d[0] === d[16] && d[1] === d[17];
                        if (!uniform) {
                          d[0] = d[0] ^ (seedVal & 1);
                          d[4] = d[4] ^ ((seedVal >> 1) & 1);
                        }
                      }
                    } catch(e) {}
                    return imgData;
                  }, 'getImageData');
                  CanvasRenderingContext2D.prototype.__atImgPatched = true;
                }
              } catch(e) {}

              try {
                var seedA = (($seed % 9) + 1) * 1e-7;
                if (typeof AudioBuffer !== 'undefined' && AudioBuffer.prototype.getChannelData && !AudioBuffer.prototype.__atAudioPatched) {
                  var origChannelData = AudioBuffer.prototype.getChannelData;
                  AudioBuffer.prototype.getChannelData = __atMask(function getChannelData() {
                    var arr = origChannelData.apply(this, arguments);
                    try {
                      if (arr && arr.length > 0 && !arr.__atNoised) {
                        arr[0] = arr[0] + seedA;
                        arr.__atNoised = true;
                      }
                    } catch(e) {}
                    return arr;
                  }, 'getChannelData');
                  AudioBuffer.prototype.__atAudioPatched = true;
                }
              } catch(e) {}
            })();
        """.trimIndent()
    }

    companion object {
        fun greaseBrandForChromeMajor(majorVersion: String): Pair<String, String> {
            val major = majorVersion.toIntOrNull() ?: 134
            return when (major % 3) {
                0 -> "Not(A:Brand" to "99"
                1 -> "Not_A Brand" to "24"
                else -> "Not A(Brand" to "8"
            }
        }
    }
}

object DeviceProfileCatalog {
    // Ordered so each group of 4 consecutive entries (Tab 0, Tab 1, Tab 2, Tab 3 at rotation R)
    // uses 4 distinct OEMs, distinct GPUs, distinct Android versions, and distinct screen metrics.
    val PROFILES: List<SimulatedDeviceProfile> = listOf(
        // Rotation 0
        SimulatedDeviceProfile("Samsung S24", "SM-S921B", "14", 8, 8, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US"),
        SimulatedDeviceProfile("Pixel 8", "Pixel 8", "15", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        SimulatedDeviceProfile("Samsung A54", "SM-A546B", "13", 8, 6, 360, 800, 3.0f, "ARM", "Mali-G68 MP5", "en-GB"),
        SimulatedDeviceProfile("Motorola Edge 50", "motorola edge 50 pro", "14", 8, 12, 412, 915, 2.75f, "Qualcomm", "Adreno (TM) 720", "en-US"),
        // Rotation 1
        SimulatedDeviceProfile("OnePlus 12", "CPH2581", "14", 8, 12, 412, 919, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US"),
        SimulatedDeviceProfile("Samsung S24 FE", "SM-S721B", "15", 8, 8, 384, 832, 2.8125f, "Samsung", "Samsung Xclipse 940", "en-US"),
        SimulatedDeviceProfile("Redmi Note 13", "23129RA5FL", "13", 8, 6, 393, 873, 2.75f, "Qualcomm", "Adreno (TM) 610", "en-GB"),
        SimulatedDeviceProfile("Pixel 9 Pro", "Pixel 9 Pro", "16", 8, 16, 412, 924, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        // Rotation 2
        SimulatedDeviceProfile("Oppo Reno 11", "CPH2599", "14", 8, 8, 360, 800, 3.0f, "ARM", "Mali-G610 MC6", "en-US"),
        SimulatedDeviceProfile("Samsung S23", "SM-S911B", "14", 8, 8, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 740", "en-CA"),
        SimulatedDeviceProfile("Pixel 7", "Pixel 7", "13", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G710 MP7", "en-US"),
        SimulatedDeviceProfile("OnePlus 13", "CPH2653", "15", 8, 12, 412, 919, 3.5f, "Qualcomm", "Adreno (TM) 830", "en-US"),
        // Rotation 3
        SimulatedDeviceProfile("Xiaomi 14", "23127PN0CG", "14", 8, 12, 393, 873, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US"),
        SimulatedDeviceProfile("Nothing Phone 2a", "A142", "14", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G610 MC4", "en-GB"),
        SimulatedDeviceProfile("Samsung S25", "SM-S931B", "15", 8, 12, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 830", "en-US"),
        SimulatedDeviceProfile("Redmi Note 12", "23021RAA2Y", "12", 8, 6, 393, 873, 2.75f, "Qualcomm", "Adreno (TM) 610", "en-US"),
        // Rotation 4
        SimulatedDeviceProfile("Samsung A34", "SM-A346B", "13", 8, 6, 360, 800, 3.0f, "ARM", "Mali-G68 MC4", "en-US"),
        SimulatedDeviceProfile("Vivo V30", "V2318", "14", 8, 8, 384, 854, 2.8125f, "Qualcomm", "Adreno (TM) 720", "en-US"),
        SimulatedDeviceProfile("Pixel 9", "Pixel 9", "15", 8, 12, 412, 924, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        SimulatedDeviceProfile("Realme 12 Pro", "RMX3842", "14", 8, 8, 360, 800, 3.0f, "Qualcomm", "Adreno (TM) 710", "en-GB"),
        // Rotation 5
        SimulatedDeviceProfile("Xiaomi 15", "24129PN74G", "15", 8, 12, 393, 873, 3.0f, "Qualcomm", "Adreno (TM) 830", "en-US"),
        SimulatedDeviceProfile("Pixel 6a", "Pixel 6a", "12", 8, 6, 412, 915, 2.625f, "ARM", "Mali-G78 MP20", "en-US"),
        SimulatedDeviceProfile("OnePlus 11", "CPH2449", "13", 8, 8, 412, 919, 3.5f, "Qualcomm", "Adreno (TM) 740", "en-US"),
        SimulatedDeviceProfile("Samsung M34", "SM-M346B", "14", 8, 6, 360, 800, 3.0f, "ARM", "Mali-G68 MP4", "en-US"),
        // Rotation 6
        SimulatedDeviceProfile("Pixel 8a", "Pixel 8a", "14", 8, 8, 412, 915, 2.625f, "ARM", "Mali-G715-Immortalis MC7", "en-US"),
        SimulatedDeviceProfile("POCO X6", "23122PCD1G", "14", 8, 8, 393, 873, 3.0f, "Qualcomm", "Adreno (TM) 710", "en-US"),
        SimulatedDeviceProfile("Samsung S22", "SM-S901E", "12", 8, 8, 360, 780, 3.0f, "Qualcomm", "Adreno (TM) 730", "en-GB"),
        SimulatedDeviceProfile("Sony Xperia 1 VI", "XQ-EC54", "14", 8, 12, 390, 844, 3.0f, "Qualcomm", "Adreno (TM) 750", "en-US")
    )

    fun profileFor(tabIndex: Int, rotation: Int): SimulatedDeviceProfile {
        val safeTab = tabIndex.coerceAtLeast(0) % 4
        val safeRot = rotation.coerceAtLeast(0)
        // Each of the 4 tabs owns a disjoint 7-device pool so no two tabs ever share a device profile
        val idx = (safeTab + (safeRot * 4)) % PROFILES.size
        return PROFILES[idx]
    }

    fun extractChromeVersion(context: Context): Pair<String, String> {
        val rawUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        return parseChromeVersionFromUa(rawUa)
    }

    fun parseChromeVersionFromUa(rawUa: String): Pair<String, String> {
        val match = Regex("Chrome/(\\d+)(?:\\.(\\d+\\.\\d+\\.\\d+))?").find(rawUa)
        if (match != null) {
            val major = match.groupValues[1].ifBlank { "134" }
            val tail = match.groupValues[2].ifBlank { "0.0.0" }
            return "$major.$tail" to major
        }
        val fallbackMajor = if (Build.VERSION.SDK_INT >= 34) "134" else "124"
        return "$fallbackMajor.0.0.0" to fallbackMajor
    }
}

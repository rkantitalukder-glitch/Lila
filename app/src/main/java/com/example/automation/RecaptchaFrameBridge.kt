package com.example.automation

object RecaptchaFrameBridge {

    fun buildDocumentStartBridgeJs(): String = """
        (function() {
          if (window.__atRcBridgeInstalled) return;
          window.__atRcBridgeInstalled = true;

          var hrefLower = '';
          try { hrefLower = (window.location && window.location.href || '').toLowerCase(); } catch(e) {}
          var isTop = false;
          try { isTop = (window === window.top); } catch(e) { isTop = false; }

          if (isTop) {
            var anchorState = null;
            var bframeState = null;
            var payloads = {};
            var payloadOrder = [];

            window.addEventListener('message', function(ev) {
              try {
                var d = ev && ev.data;
                if (!d || d.__atRc !== 1) return;
                if (d.kind === 'anchor') {
                  anchorState = {
                    ts: Date.now(),
                    checked: !!d.checked,
                    hasError: !!d.hasError,
                    hasCheckbox: !!d.hasCheckbox
                  };
                } else if (d.kind === 'bframe') {
                  bframeState = {
                    ts: Date.now(),
                    active: !!d.active,
                    dosCaptcha: !!d.dosCaptcha,
                    verifyDisabled: !!d.verifyDisabled,
                    waitingDynamic: !!d.waitingDynamic,
                    incorrectResponse: !!d.incorrectResponse,
                    selectMoreError: !!d.selectMoreError,
                    promptText: d.promptText || '',
                    isDynamic: !!d.isDynamic,
                    gridCount: d.gridCount || 0,
                    tileCount: d.tileCount || 0,
                    verifyLabel: d.verifyLabel || 'verify',
                    allImagesLoaded: !!d.allImagesLoaded
                  };
                } else if (d.kind === 'bframe_payload' && d.reqId) {
                  payloads[d.reqId] = d;
                  payloadOrder.push(d.reqId);
                  if (payloadOrder.length > 8) {
                    var oldId = payloadOrder.shift();
                    if (oldId) delete payloads[oldId];
                  }
                }
              } catch(e) {}
            }, false);

            var isFrameVis = function(el) {
              if (!el || !el.isConnected) return false;
              var cur = el;
              while (cur && cur.nodeType === 1) {
                var st = window.getComputedStyle(cur);
                if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') <= 0.02) return false;
                cur = cur.parentElement;
              }
              var r = el.getBoundingClientRect();
              return r && r.width > 12 && r.height > 12 && r.bottom > -200 && r.top < 4000 && r.right > -200 && r.left < 4000;
            };

            var collectIframes = function() {
              var out = [];
              var visit = function(root) {
                if (!root || typeof root.querySelectorAll !== 'function') return;
                try {
                  var ifs = root.querySelectorAll('iframe');
                  for (var i = 0; i < ifs.length; i++) out.push(ifs[i]);
                } catch(e) {}
                try {
                  var all = root.querySelectorAll('*');
                  for (var j = 0; j < all.length; j++) {
                    if (all[j] && all[j].shadowRoot) visit(all[j].shadowRoot);
                  }
                } catch(e) {}
              };
              visit(document);
              return out;
            };

            var bridgeApi = {
              getState: function() {
                var now = Date.now();
                var frames = collectIframes();
                var visFrames = frames.filter(isFrameVis);
                var bframeEl = visFrames.find(function(fr) {
                  var r = fr.getBoundingClientRect();
                  var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                  if (meta.includes('bframe') || meta.includes('challenge')) return r.width >= 140 && r.height >= 150;
                  if (meta.includes('recaptcha') && !meta.includes('anchor')) return r.width >= 150 && r.height >= 180;
                  return false;
                });
                var anchorEl = visFrames.find(function(fr) {
                  var r = fr.getBoundingClientRect();
                  var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                  if (meta.includes('anchor')) return r.width >= 140 && r.height >= 35 && r.height <= 170;
                  return meta.includes('recaptcha') && !meta.includes('bframe') && r.width >= 140 && r.height >= 35 && r.height <= 160;
                });
                var freshAnchor = (anchorState && (now - anchorState.ts) < 5000) ? anchorState : null;
                var freshBframe = (bframeState && (now - bframeState.ts) < 5000) ? bframeState : null;
                var vv = window.visualViewport;
                var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                var bRect = bframeEl ? bframeEl.getBoundingClientRect() : null;
                var aRect = anchorEl ? anchorEl.getBoundingClientRect() : null;
                return JSON.stringify({
                  bframeDomVisible: !!bframeEl,
                  anchorDomVisible: !!anchorEl,
                  bframeRect: bRect ? { left: bRect.left, top: bRect.top, width: bRect.width, height: bRect.height } : null,
                  anchorRect: aRect ? { left: aRect.left, top: aRect.top, width: aRect.width, height: aRect.height } : null,
                  anchor: freshAnchor,
                  bframe: freshBframe,
                  iw: iw,
                  ih: ih
                });
              },
              sendCmd: function(cmdObj) {
                var frames = collectIframes();
                var sent = 0;
                for (var i = 0; i < frames.length; i++) {
                  try {
                    if (frames[i] && frames[i].contentWindow) {
                      frames[i].contentWindow.postMessage(cmdObj, '*');
                      sent++;
                    }
                  } catch(e) {}
                }
                return sent;
              },
              popPayload: function(reqId) {
                var p = payloads[reqId];
                if (!p) return null;
                delete payloads[reqId];
                return JSON.stringify(p);
              }
            };

            try {
              Object.defineProperty(window, '__atRcBridge', {
                value: bridgeApi,
                enumerable: false,
                configurable: true,
                writable: false
              });
            } catch(e) {
              window.__atRcBridge = bridgeApi;
            }
            return;
          }

          // Subframe: reCAPTCHA anchor checkbox
          if (hrefLower.includes('/recaptcha/') && hrefLower.includes('anchor')) {
            var dispatchClick = function(el) {
              if (!el) return;
              var r = el.getBoundingClientRect();
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              if (isNaN(cx) || isNaN(cy)) return;
              ['mouseover', 'mouseenter', 'mousedown', 'mouseup', 'click', 'mouseout'].forEach(function(type) {
                try {
                  el.dispatchEvent(new MouseEvent(type, {
                    detail: type === 'mouseover' ? 0 : 1,
                    view: window,
                    bubbles: true,
                    cancelable: true,
                    clientX: cx,
                    clientY: cy
                  }));
                } catch(e) {}
              });
            };

            var reportAnchor = function() {
              try {
                var cb = document.querySelector('#recaptcha-anchor') ||
                  document.querySelector('[role="checkbox"]') ||
                  document.querySelector('.recaptcha-checkbox');
                var checked = cb ? (cb.getAttribute('aria-checked') === 'true') : false;
                var errEl = document.querySelector('.rc-anchor-error-message');
                var hasError = !!(errEl && errEl.innerText && errEl.innerText.trim().length > 0);
                window.top.postMessage({
                  __atRc: 1,
                  kind: 'anchor',
                  checked: checked,
                  hasError: hasError,
                  hasCheckbox: !!cb
                }, '*');
              } catch(e) {}
            };

            window.addEventListener('message', function(ev) {
              try {
                var d = ev && ev.data;
                if (!d || d.__atRcCmd !== 'click_anchor') return;
                var cb = document.querySelector('#recaptcha-anchor') ||
                  document.querySelector('.recaptcha-checkbox-border') ||
                  document.querySelector('[role="checkbox"]');
                if (cb && cb.getAttribute('aria-checked') !== 'true') {
                  dispatchClick(cb);
                  setTimeout(reportAnchor, 150);
                }
              } catch(e) {}
            }, false);

            setInterval(reportAnchor, 350);
            if (document.readyState !== 'loading') reportAnchor();
            else document.addEventListener('DOMContentLoaded', reportAnchor);
            return;
          }

          // Subframe: reCAPTCHA bframe image challenge
          if (hrefLower.includes('/recaptcha/') && (hrefLower.includes('bframe') || hrefLower.includes('challenge'))) {
            var isVis = function(el) {
              if (!el || !el.isConnected) return false;
              var cur = el;
              while (cur && cur.nodeType === 1) {
                var st = window.getComputedStyle(cur);
                if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                cur = cur.parentElement;
              }
              var r = el.getBoundingClientRect();
              return r && r.width > 4 && r.height > 4;
            };

            var fireClick = function(el) {
              if (!el) return;
              try { if (el.scrollIntoView) el.scrollIntoView({ block: 'nearest', behavior: 'auto' }); } catch(e) {}
              var r = el.getBoundingClientRect();
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              if (isNaN(cx) || isNaN(cy)) return;
              ['mouseover', 'mouseenter', 'mousedown', 'mouseup', 'click', 'mouseout'].forEach(function(type) {
                try {
                  el.dispatchEvent(new MouseEvent(type, {
                    detail: type === 'mouseover' ? 0 : 1,
                    view: window,
                    bubbles: true,
                    cancelable: true,
                    clientX: cx,
                    clientY: cy
                  }));
                } catch(e) {}
              });
            };

            var imgToDataUrl = function(img) {
              return new Promise(function(resolve) {
                if (!img) { resolve(null); return; }
                var tryCanvas = function() {
                  try {
                    var w = img.naturalWidth || img.width;
                    var h = img.naturalHeight || img.height;
                    if (!w || !h) return null;
                    var canvas = document.createElement('canvas');
                    canvas.width = w;
                    canvas.height = h;
                    var ctx = canvas.getContext('2d');
                    ctx.drawImage(img, 0, 0, w, h);
                    return canvas.toDataURL('image/jpeg', 0.92);
                  } catch(e) {
                    return null;
                  }
                };
                var done = function() {
                  var cUrl = tryCanvas();
                  if (cUrl) { resolve(cUrl); return; }
                  var src = img.src;
                  if (!src) { resolve(null); return; }
                  fetch(src, { credentials: 'include' })
                    .then(function(r) { return r.blob(); })
                    .then(function(blob) {
                      var fr = new FileReader();
                      fr.onloadend = function() { resolve(fr.result || null); };
                      fr.onerror = function() { resolve(null); };
                      fr.readAsDataURL(blob);
                    })
                    .catch(function() { resolve(null); });
                };
                if (img.complete && img.naturalWidth > 0) {
                  done();
                } else {
                  var settled = false;
                  var finish = function() {
                    if (settled) return;
                    settled = true;
                    done();
                  };
                  img.addEventListener('load', finish, { once: true });
                  setTimeout(finish, 1400);
                }
              });
            };

            var readMeta = function() {
              var root = document.querySelector('#rc-imageselect');
              var dos = isVis(document.querySelector('.rc-doscaptcha-header'));
              var verifyBtn = document.querySelector('#recaptcha-verify-button');
              var verifyDisabled = !!(verifyBtn && verifyBtn.disabled);
              var verifyLabel = verifyBtn ? ((verifyBtn.innerText || verifyBtn.textContent || 'verify').trim().toLowerCase()) : 'verify';
              var waitingDynamic = document.querySelectorAll('.rc-imageselect-dynamic-selected').length > 0;
              var incorrect = isVis(document.querySelector('.rc-imageselect-incorrect-response'));
              var selectMore = [
                '.rc-imageselect-error-select-more',
                '.rc-imageselect-error-dynamic-more',
                '.rc-imageselect-error-select-something'
              ].some(function(s) { return isVis(document.querySelector(s)); });
              var inst = document.querySelector('.rc-imageselect-instructions');
              var lines = inst ? (inst.innerText || '').split('\n').map(function(s) { return s.trim(); }).filter(Boolean) : [];
              var promptText = lines.slice(0, 2).join(' ').replace(/\s+/g, ' ').trim();
              var isDynamic = (lines.length >= 3 && !/click skip|if there are none/i.test(lines[2] || '')) ||
                /none left|once there are none|click verify once/i.test(lines.join(' '));
              var cells = Array.from(document.querySelectorAll('table tr td'));
              var allLoaded = cells.length > 0 && cells.every(function(td) {
                var im = td.querySelector('img');
                return im && im.complete && im.naturalWidth > 0 && !!im.src;
              });
              return {
                active: !!root,
                dosCaptcha: dos,
                verifyDisabled: verifyDisabled,
                verifyLabel: verifyLabel,
                waitingDynamic: waitingDynamic,
                incorrectResponse: incorrect,
                selectMoreError: selectMore,
                promptText: promptText,
                isDynamic: isDynamic,
                gridCount: cells.length,
                tileCount: cells.length,
                allImagesLoaded: allLoaded,
                cells: cells
              };
            };

            var reportBframe = function() {
              try {
                var m = readMeta();
                window.top.postMessage({
                  __atRc: 1,
                  kind: 'bframe',
                  active: m.active,
                  dosCaptcha: m.dosCaptcha,
                  verifyDisabled: m.verifyDisabled,
                  verifyLabel: m.verifyLabel,
                  waitingDynamic: m.waitingDynamic,
                  incorrectResponse: m.incorrectResponse,
                  selectMoreError: m.selectMoreError,
                  promptText: m.promptText,
                  isDynamic: m.isDynamic,
                  gridCount: m.gridCount,
                  tileCount: m.tileCount,
                  allImagesLoaded: m.allImagesLoaded
                }, '*');
              } catch(e) {}
            };

            window.addEventListener('message', function(ev) {
              var d = ev && ev.data;
              if (!d || !d.__atRcCmd) return;

              if (d.__atRcCmd === 'capture_bframe') {
                (async function() {
                  try {
                    var m = readMeta();
                    var cells = m.cells;
                    var skip = Array.isArray(d.skipUrls) ? d.skipUrls : [];
                    var backgroundUrl = null;
                    var bgImgEl = null;
                    var tileUrls = [];
                    var selectedIndices = [];
                    var hasDynamicTiles = false;

                    for (var i = 0; i < cells.length; i++) {
                      var td = cells[i];
                      if (td.classList.contains('rc-imageselect-tileselected')) {
                        selectedIndices.push(i);
                      }
                      var im = td.querySelector('img');
                      var src = im && im.src ? im.src.trim() : '';
                      tileUrls.push(src);
                      if (im && im.naturalWidth >= 300) {
                        backgroundUrl = src;
                        bgImgEl = im;
                      } else if (im && im.naturalWidth > 0 && im.naturalWidth < 250) {
                        hasDynamicTiles = true;
                      }
                    }
                    if (hasDynamicTiles) {
                      backgroundUrl = null;
                      bgImgEl = null;
                    }

                    var fullImageBase64 = null;
                    var tileImagesBase64 = {};
                    if (bgImgEl) {
                      fullImageBase64 = await imgToDataUrl(bgImgEl);
                    } else {
                      for (var j = 0; j < cells.length; j++) {
                        var u = tileUrls[j];
                        if (!u || skip.indexOf(u) !== -1) continue;
                        var tileImg = cells[j].querySelector('img');
                        var b64 = await imgToDataUrl(tileImg);
                        if (b64) tileImagesBase64[String(j)] = b64;
                      }
                    }

                    window.top.postMessage({
                      __atRc: 1,
                      kind: 'bframe_payload',
                      reqId: d.reqId,
                      promptText: m.promptText,
                      isDynamic: m.isDynamic,
                      gridCount: cells.length,
                      backgroundUrl: backgroundUrl,
                      tileUrls: tileUrls,
                      selectedIndices: selectedIndices,
                      fullImageBase64: fullImageBase64,
                      tileImagesBase64: tileImagesBase64
                    }, '*');
                  } catch(e) {}
                })();
                return;
              }

              if (d.__atRcCmd === 'click_tiles') {
                (async function() {
                  var cells = Array.from(document.querySelectorAll('table tr td'));
                  var indices = Array.isArray(d.indices) ? d.indices : [];
                  var delayMs = Number(d.delayMs || 260);
                  for (var k = 0; k < indices.length; k++) {
                    var idx = indices[k];
                    var cell = cells[idx];
                    if (!cell) continue;
                    if (!cell.classList.contains('rc-imageselect-tileselected')) {
                      fireClick(cell);
                    }
                    if (k < indices.length - 1) {
                      await new Promise(function(res) { setTimeout(res, delayMs); });
                    }
                  }
                  setTimeout(reportBframe, 120);
                })();
                return;
              }

              if (d.__atRcCmd === 'click_verify') {
                var vBtn = document.querySelector('#recaptcha-verify-button');
                if (vBtn && !vBtn.disabled) {
                  fireClick(vBtn);
                  setTimeout(reportBframe, 200);
                }
                return;
              }

              if (d.__atRcCmd === 'click_reload') {
                var rBtn = document.querySelector('#recaptcha-reload-button');
                if (rBtn) {
                  fireClick(rBtn);
                  setTimeout(reportBframe, 250);
                }
              }
            }, false);

            setInterval(reportBframe, 350);
            if (document.readyState !== 'loading') reportBframe();
            else document.addEventListener('DOMContentLoaded', reportBframe);
          }
        })();
    """.trimIndent()
}

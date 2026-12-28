(() => {
  "use strict";
  const grid = document.getElementById("grid");
  const status = document.getElementById("status");
  const bar = document.getElementById("bar");
  const zoom = document.getElementById("zoom");
  const number = n => n.toLocaleString(document.documentElement.lang);
  const message = text => {status.textContent = text; bar.hidden = true;};
  document.getElementById("close").onclick = () => zoom.close();
  zoom.onclose = () => zoom.querySelector("canvas")?.remove();

  // Never attach the source image to the DOM. Inspect exactly the static pixels
  // that would be shown. Do not request a full-size URL on tap.
  async function checked(index) {
    const image = new Image();
    image.src = "/tile/" + index;
    await image.decode();
    if (!image.naturalWidth || !image.naturalHeight ||
        Math.max(image.naturalWidth, image.naturalHeight) > 512) throw new Error();
    const canvas = document.createElement("canvas");
    canvas.width = image.naturalWidth;
    canvas.height = image.naturalHeight;
    canvas.getContext("2d",{alpha:false}).drawImage(image,0,0);
    const result = await SitrVision.classify(canvas);
    if (result?.safe !== true) return null;
    const tile = document.createElement("button");
    tile.type = "button";
    tile.setAttribute("aria-label","تكبير الصورة المفحوصة " + number(index+1));
    tile.append(canvas);
    tile.onclick = () => {
      if (zoom.open || !zoom.showModal) return;
      const full = document.createElement("canvas");
      full.width = canvas.width;
      full.height = canvas.height;
      full.getContext("2d").drawImage(canvas,0,0);
      zoom.append(full);
      zoom.showModal();
    };
    return tile;
  }

  async function run() {
    if (!globalThis.SitrVision) throw new Error();
    const response = await fetch("/count",{cache:"no-store",credentials:"omit"});
    if (!response.ok) throw new Error();
    const count = await response.json();
    if (!Number.isInteger(count) || count < 0 || count > 24) throw new Error();
    if (!count) return message("لم نجد صورًا قابلة للفحص. جرّب عبارة أخرى.");
    bar.max = count;
    bar.value = 0;
    const boxes = Array.from({length:count}, () => {
      const box = document.createElement("div");
      box.className = "cover";
      box.textContent = "بانتظار الفحص";
      grid.append(box);
      return box;
    });
    let shown = 0, hidden = 0, errors = 0;
    // Two downloads at most. The model serializes inference.
    let next = 0;
    const worker = async () => {
      while (next < count) {
        const i = next++;
        const box = boxes[i];
        box.textContent = "جارٍ الفحص…";
        try {
          const tile = await checked(i);
          if (tile) {box.replaceWith(tile); ++shown;}
          else {box.textContent = "حجبها سِتر"; ++hidden;}
        } catch {
          ++errors;
          box.textContent = "تعذّر الفحص";
        }
        bar.value = shown + hidden + errors;
        status.textContent = "فحصنا " + number(bar.value) + " من " + number(count);
      }
    };
    await Promise.all([worker(),worker()]);
    if (errors === count) return message("تعذّر فحص الصور. أبقيناها مخفية، جرّب مجددًا.");
    message("المعروضة " + number(shown) + "  ·  المحجوبة " + number(hidden)
            + (errors ? "  ·  تعذّر فحص " + number(errors) : ""));
  }
  run().catch(() => message("تعذّر تحميل النتائج بأمان. راجع الاتصال ثم أعد المحاولة."));
})();

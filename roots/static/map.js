/* Progressive enhancement for server-filtered results. All geometry is local. */
(() => {
  "use strict";

  const results = document.querySelector(".results");
  const views = document.querySelectorAll("[data-view]");
  const modeField = document.querySelector('input[name="view"]');
  const narrow = window.matchMedia("(max-width: 760px)");
  const map = document.getElementById("map");
  const viewport = map.querySelector(".viewport");
  const land = map.querySelector(".land");
  const popup = map.querySelector(".popup");
  const info = document.getElementById("pin-info");
  const close = popup.querySelector("button");
  const zoomIn = document.getElementById("zoom-in");
  const zoomOut = document.getElementById("zoom-out");
  const width = Number(land.dataset.width);
  const height = Number(land.dataset.height);
  land.style.width = width + "px";
  land.style.height = height + "px";

  const markers = Array.from(map.querySelectorAll("[data-pin]"), pin => ({
    pin,
    x: Number(pin.dataset.x),
    y: Number(pin.dataset.y),
    label: pin.getAttribute("aria-label"),
    number: pin.textContent.trim(),
    card: document.getElementById("place-" + pin.dataset.pin),
  }));
  // A saved map preference must never hide delivery-only or empty results.
  if (!markers.length) {
    modeField.value = "list";
    return;
  }
  const clamp = (value, min, max) => Math.max(min, Math.min(max, value));
  let centerX, centerY, scale, selected, drag;
  let fittedWidth, fittedHeight;
  const minScale = 0.1;
  const maxScale = 3;

  function clearSelection() {
    popup.hidden = true;
    if (selected) selected.card.classList.remove("active");
    selected = null;
    for (const marker of markers) marker.pin.classList.remove("active");
  }

  // Co-located resources share a marker. The popup links to every card in it.
  function draw() {
    const w = viewport.clientWidth, h = viewport.clientHeight;
    const left = w / 2 - centerX * scale;
    const top = h / 2 - centerY * scale;
    land.style.transform = 'translate(' + left + 'px,' + top + 'px) scale(' + scale + ')';
    zoomIn.disabled = scale >= maxScale;
    zoomOut.disabled = scale <= minScale;
    const visible = [];
    for (const marker of markers) {
      const x = left + marker.x * scale;
      const y = top + marker.y * scale;
      const pin = marker.pin;
      pin.hidden = true;
      if (x < 0 || y < 0 || x > w || y > h) continue;
      const group = visible.find(m => Math.abs(m.x - x) < 40 && Math.abs(m.y - y) < 43);
      if (group) {
        group.members.push(marker);
        continue;
      }
      pin.hidden = false;
      pin.style.left = x + "px";
      pin.style.top = y + "px";
      visible.push({pin, x, y, members: [marker]});
    }
    for (const {pin, members} of visible) {
      for (const marker of members) marker.group = members;
      const multiple = members.length > 1;
      pin.firstElementChild.textContent = multiple ? "×" + members.length : members[0].number;
      pin.setAttribute("aria-label", multiple ? members.length + " nearby places" : members[0].label);
      pin.classList.toggle("active", members.includes(selected));
    }
  }

  function fit() {
    const w = viewport.clientWidth, h = viewport.clientHeight;
    if (!w || !h) return;
    fittedWidth = w;
    fittedHeight = h;
    clearSelection();
    if (markers.length) {
      const xs = markers.map(m => m.x), ys = markers.map(m => m.y);
      const dx = Math.max(...xs) - Math.min(...xs);
      const dy = Math.max(...ys) - Math.min(...ys);
      // Leave room for the controls at the right and the legend below.
      scale = clamp(Math.min((w - 110) / Math.max(dx, 1), (h - 125) / Math.max(dy, 1)),
                    minScale, 1.45);
      centerX = Math.min(...xs) + dx / 2 + 20 / scale;
      centerY = Math.min(...ys) + dy / 2;
    } else {
      // Boston, Cambridge and the inner suburbs.
      centerX = 893;
      centerY = 1089;
      scale = Math.max(w / 1020, h / 610);
    }
    draw();
  }

  function setMode(requested) {
    const mode = requested === "both" && narrow.matches ? "list" : requested;
    modeField.value = mode;
    results.dataset.mode = mode;
    for (const view of views) {
      view.setAttribute("aria-pressed", String(view.dataset.view === mode));
    }
    clearSelection();
    if (mode !== "list") fit();
  }

  function cardLink(link, marker) {
    link.textContent = marker.label;
    link.href = marker.pin.getAttribute("href");
    link.onclick = event => {
      event.preventDefault();
      if (results.dataset.mode === "map") setMode(narrow.matches ? "list" : "both");
      clearSelection();
      marker.card.focus({preventScroll: true});
      marker.card.scrollIntoView({block: "center"});
    };
  }

  function show(marker) {
    clearSelection();
    selected = marker;
    marker.card.classList.add("active");
    marker.group[0].pin.classList.add("active");
    popup.querySelectorAll("a:not(#pin-info)").forEach(link => link.remove());
    cardLink(info, marker);
    for (const neighbor of marker.group) {
      if (neighbor === marker) continue;
      const link = document.createElement("a");
      cardLink(link, neighbor);
      popup.insertBefore(link, close);
    }
    popup.hidden = false;
    popup.scrollTop = 0;
    info.focus({preventScroll: true});
  }

  function dismiss() {
    const trigger = selected?.group[0].pin;
    clearSelection();
    if (trigger) trigger.focus({preventScroll: true});
  }

  for (const marker of markers) {
    marker.pin.addEventListener("click", event => {
      event.preventDefault();
      show(marker);
    });
    marker.card.querySelector("[data-locate]").addEventListener("click", () => {
      if (results.dataset.mode === "list") setMode(narrow.matches ? "map" : "both");
      centerX = marker.x;
      centerY = marker.y;
      scale = Math.max(1, scale);
      draw();
      map.scrollIntoView({block: "center"});
      show(marker);
    });
  }

  function pan(x, y) {
    clearSelection();
    centerX = clamp(x, 0, width);
    centerY = clamp(y, 0, height);
    draw();
  }

  function zoom(factor) {
    clearSelection();
    scale = clamp(scale * factor, minScale, maxScale);
    draw();
  }

  viewport.addEventListener("pointerdown", event => {
    if (!event.isPrimary || event.button !== 0 || event.target.closest("[data-pin]")) return;
    clearSelection();
    viewport.setPointerCapture(event.pointerId);
    drag = {x: event.clientX, y: event.clientY, startX: centerX, startY: centerY};
  });
  viewport.addEventListener("pointermove", event => {
    if (!drag || !viewport.hasPointerCapture(event.pointerId)) return;
    pan(drag.startX - (event.clientX - drag.x) / scale,
        drag.startY - (event.clientY - drag.y) / scale);
  });
  viewport.addEventListener("lostpointercapture", () => { drag = null; });
  viewport.addEventListener("keydown", event => {
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    const step = 60 / scale;
    switch (event.key) {
      case "ArrowLeft": pan(centerX - step, centerY); break;
      case "ArrowRight": pan(centerX + step, centerY); break;
      case "ArrowUp": pan(centerX, centerY - step); break;
      case "ArrowDown": pan(centerX, centerY + step); break;
      case "+": case "=": zoom(1.35); break;
      case "-": zoom(1 / 1.35); break;
      case "Home": fit(); break;
      default: return;
    }
    event.preventDefault();
  });
  map.addEventListener("keydown", event => {
    if (event.key === "Escape") dismiss();
  });
  close.addEventListener("click", dismiss);
  zoomIn.addEventListener("click", () => zoom(1.35));
  zoomOut.addEventListener("click", () => zoom(1 / 1.35));
  document.getElementById("fit").addEventListener("click", fit);
  for (const view of views) {
    view.addEventListener("click", () => setMode(view.dataset.view));
  }
  narrow.addEventListener("change", () => {
    if (narrow.matches && results.dataset.mode === "both") setMode("list");
  });
  document.documentElement.classList.add("enhanced");
  setMode(modeField.value || (narrow.matches ? "list" : "both"));
  // Avoid losing an active selection when opening the map from a list card.
  new ResizeObserver(() => {
    if (viewport.clientWidth !== fittedWidth || viewport.clientHeight !== fittedHeight) fit();
  }).observe(viewport);
})();

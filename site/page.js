(() => {
  "use strict";
  const $ = selector => document.querySelector(selector);
  const root = document.documentElement;
  const picker = $("#language");
  const texts = document.querySelectorAll("[data-t]");
  const labels = document.querySelectorAll("[data-label]");
  const arabic = { title: document.title, copied: "تم نسخ الرابط" };
  texts.forEach(node => { arabic[node.dataset.t] = node.textContent; });
  labels.forEach(node => { arabic[node.dataset.label] = node.getAttribute("aria-label"); });
  const languages = new Map(Array.from(picker.options, option => [option.value, option.text]));
  const translations = new Map([["ar", arabic]]);
  let request = 0;
  let current = arabic;

  async function setLanguage(lang, remember) {
    if (!languages.has(lang)) return;
    const id = ++request;
    try {
      if (!translations.has(lang)) {
        const response = await fetch("site/i18n/" + lang + ".json?v=1220");
        if (!response.ok) throw new Error("Translation unavailable");
        const data = await response.json();
        if (!Object.keys(arabic).every(key => typeof data[key] === "string" && data[key].trim())) {
          throw new Error("Incomplete translation");
        }
        translations.set(lang, data);
      }
      if (id !== request) return;
      current = translations.get(lang);
      root.lang = picker.value = lang;
      root.dir = ["ar", "ur"].includes(lang) ? "rtl" : "ltr";
      document.title = current.title;
      $("#locale-name").textContent = languages.get(lang);
      for (const link of document.querySelectorAll("a[data-policy]")) {
        link.hreflang = lang === "ar" ? "ar" : "en";
        link.hash = link.dataset.policy + (lang === "ar" ? "-ar" : "");
      }
      texts.forEach(node => { node.textContent = current[node.dataset.t]; });
      labels.forEach(node => node.setAttribute("aria-label", current[node.dataset.label]));
      $('meta[name="description"]').content = [current.intro, current.notice, current.included].join(" ");
    } catch {
      if (id === request) picker.value = root.lang;
      return;
    }
    if (remember) {
      const url = new URL(location.href);
      if (lang === "ar") url.searchParams.delete("lang");
      else url.searchParams.set("lang", lang);
      history.replaceState(null, "", url);
      try { localStorage.setItem("sitr-language", lang); } catch { /* Storage is optional. */ }
    }
  }

  const tabs = document.querySelectorAll(".toggle button");
  function showGuide(selected) {
    for (const tab of tabs) {
      tab.setAttribute("aria-pressed", String(tab === selected));
      document.getElementById(tab.getAttribute("aria-controls")).hidden = tab !== selected;
    }
  }
  for (const tab of tabs) tab.addEventListener("click", () => showGuide(tab));
  showGuide($("#phone-tab"));

  const menu = $(".menu-toggle");
  const bar = $(".bar");
  function showMenu(open) {
    menu.setAttribute("aria-expanded", String(open));
    bar.classList.toggle("open", open);
  }
  menu.addEventListener("click", () => showMenu(!bar.classList.contains("open")));
  document.addEventListener("click", event => {
    if (!menu.contains(event.target)) showMenu(false);
  });
  document.addEventListener("keydown", event => {
    if (event.key === "Escape" && bar.classList.contains("open")) {
      showMenu(false);
      menu.focus();
    }
  });
  const sections = Array.from(document.querySelectorAll("nav a"));
  function updateSection() {
    const active = sections.filter(a => $(a.hash).getBoundingClientRect().top <= innerHeight * .33).pop();
    for (const link of sections) {
      if (link === active) link.setAttribute("aria-current", "location");
      else link.removeAttribute("aria-current");
    }
  }
  window.addEventListener("scroll", updateSection, { passive: true });
  updateSection();

  function openLinkedDetails() {
    if (location.hash === "#android-beta") {
      history.replaceState(null, "", location.pathname + location.search + "#downloads");
      $("#downloads").scrollIntoView();
    }
    if (["#linux-help", "#windows-help"].includes(location.hash)) $(location.hash).open = true;
  }
  for (const link of document.querySelectorAll('.links a[href^="#"]')) {
    link.addEventListener("click", () => { $(link.hash).open = true; });
  }
  window.addEventListener("hashchange", openLinkedDetails);
  openLinkedDetails();

  const feedback = $("#feedback");
  const copyLabel = $('#copy [data-t="copy"]');
  let restore;
  $("#copy").addEventListener("click", async () => {
    const target = new URL($('link[rel="canonical"]').href);
    if (root.lang !== "ar") target.searchParams.set("lang", root.lang);
    target.hash = "downloads";
    const url = target.href;
    try {
      await navigator.clipboard.writeText(url);
      clearTimeout(restore);
      feedback.textContent = copyLabel.textContent = current.copied;
      restore = setTimeout(() => {
        copyLabel.textContent = current.copy;
        feedback.textContent = "";
      }, 2300);
    } catch {
      const input = $("#copy-url");
      input.value = url;
      if ($("#share").showModal) $("#share").showModal();
      else return window.prompt(current.copyHelp, url);
      input.focus();
      input.select();
    }
  });

  picker.addEventListener("change", () => setLanguage(picker.value, true));
  const requested = new URLSearchParams(location.search).get("lang");
  let preferred;
  try { preferred = localStorage.getItem("sitr-language"); } catch { /* Use the default language. */ }
  root.classList.add("js");
  setLanguage(languages.has(requested) ? requested : preferred || "ar", false);
})();

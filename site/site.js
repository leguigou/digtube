const showcase = document.querySelector(".showcase");
const tablist = document.querySelector(".preview-tabs");
const tabs = Array.from(tablist.querySelectorAll("a"));
const panels = tabs.map((tab) => document.querySelector(tab.hash));

function selectTab(index, focus = false) {
  tabs.forEach((tab, position) => {
    const active = position === index;
    tab.setAttribute("aria-selected", String(active));
    tab.tabIndex = active ? 0 : -1;
    panels[position].hidden = !active;
  });
  if (focus) tabs[index].focus();
}

tablist.setAttribute("role", "tablist");
tabs.forEach((tab, index) => {
  tab.setAttribute("role", "tab");
  tab.setAttribute("aria-controls", panels[index].id);
  panels[index].setAttribute("role", "tabpanel");
  panels[index].setAttribute("aria-labelledby", tab.id);
  panels[index].tabIndex = 0;
  tab.addEventListener("click", (event) => {
    event.preventDefault();
    selectTab(index);
  });
  tab.addEventListener("keydown", (event) => {
    const keys = {
      ArrowRight: (index + 1) % tabs.length,
      ArrowLeft: (index + tabs.length - 1) % tabs.length,
      Home: 0,
      End: tabs.length - 1,
      " ": index,
    };
    if (!Object.hasOwn(keys, event.key)) return;
    event.preventDefault();
    selectTab(keys[event.key], true);
  });
});
function selectHash() {
  const match = tabs.findIndex((tab) => tab.hash === location.hash);
  if (match >= 0) selectTab(match);
}
showcase.classList.add("tabs-ready");
selectTab(0);
selectHash();
window.addEventListener("hashchange", selectHash);

const motion = matchMedia("(prefers-reduced-motion: reduce)");
const stage = document.querySelector(".hero-stage");
const devices = Array.from(stage.querySelectorAll("[data-depth]"));
let frame = 0;
let pointer = 0;
let stageVisible = true;

function updateParallax() {
  frame = 0;
  if (motion.matches || !stageVisible) return;
  const bounds = stage.getBoundingClientRect();
  const travel = Math.max(-1, Math.min(1, (innerHeight * .42 - bounds.top - bounds.height * .5) / innerHeight));
  devices.forEach((device) => {
    const depth = Number(device.dataset.depth);
    device.style.setProperty("--parallax-y", `${travel * depth}px`);
    device.style.setProperty("--parallax-x", `${pointer * depth * .35}px`);
  });
}

function queueParallax() {
  if (!frame && !motion.matches && stageVisible) frame = requestAnimationFrame(updateParallax);
}

window.addEventListener("scroll", queueParallax, { passive: true });
window.addEventListener("resize", queueParallax);
stage.addEventListener("pointermove", (event) => {
  if (event.pointerType !== "mouse") return;
  const bounds = stage.getBoundingClientRect();
  pointer = (event.clientX - bounds.left) / bounds.width - .5;
  queueParallax();
}, { passive: true });
stage.addEventListener("pointerleave", () => {
  pointer = 0;
  queueParallax();
});
motion.addEventListener("change", () => {
  devices.forEach((device) => {
    device.style.removeProperty("--parallax-x");
    device.style.removeProperty("--parallax-y");
  });
  queueParallax();
});

if ("IntersectionObserver" in window) {
  new IntersectionObserver(([entry]) => {
    stageVisible = entry.isIntersecting;
    queueParallax();
  }).observe(stage);
  const reveals = new IntersectionObserver((entries, observer) => {
    entries.filter((entry) => entry.isIntersecting).forEach(({ target }) => {
      if (!motion.matches) target.classList.add("seen");
      observer.unobserve(target);
    });
  }, { threshold: .12 });
  document.querySelectorAll("[data-reveal]").forEach((section) => reveals.observe(section));
}
queueParallax();

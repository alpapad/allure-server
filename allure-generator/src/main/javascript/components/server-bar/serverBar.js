// Added by allure-server: the top bar of the Monnett Reporting server, so a report links back to the server pages.
import "./styles.scss";
import logoUrl from "./monnett-logo.svg";

const THEME_KEY = "allure-server-theme";

const LINKS = [
  { title: "Reports", href: "/app/reports", active: true },
  { title: "Results", href: "/app/results" },
  { title: "Runs", href: "/app/runs" },
  { title: "About", href: "/app/about" },
  { title: "Swagger ↗", href: "/swagger-ui.html", external: true },
];

const MOON =
  '<svg class="server-bar__icon server-bar__icon_moon" aria-hidden="true" fill="none" viewBox="0 0 24 24" ' +
  'stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' +
  '<path d="M21 12.79A9 9 0 1111.21 3 7 7 0 0021 12.79z"/></svg>';
const SUN =
  '<svg class="server-bar__icon server-bar__icon_sun" aria-hidden="true" fill="none" viewBox="0 0 24 24" ' +
  'stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' +
  '<circle cx="12" cy="12" r="5"/><line x1="12" y1="1" x2="12" y2="3"/><line x1="12" y1="21" x2="12" y2="23"/>' +
  '<line x1="4.22" y1="4.22" x2="5.64" y2="5.64"/><line x1="18.36" y1="18.36" x2="19.78" y2="19.78"/>' +
  '<line x1="1" y1="12" x2="3" y2="12"/><line x1="21" y1="12" x2="23" y2="12"/>' +
  '<line x1="4.22" y1="19.78" x2="5.64" y2="18.36"/><line x1="18.36" y1="5.64" x2="19.78" y2="4.22"/></svg>';

const element = (tag, className, attributes = {}) => {
  const node = document.createElement(tag);
  node.className = className;
  Object.keys(attributes).forEach((name) => node.setAttribute(name, attributes[name]));
  return node;
};

const toggleTheme = () => {
  const root = document.documentElement;
  const next = root.dataset.theme === "light" ? "dark" : "light";
  root.dataset.theme = next;
  try {
    localStorage.setItem(THEME_KEY, next);
  } catch (e) {
    // No storage (private mode): the choice is kept for this page only.
  }
};

const buildBar = () => {
  const bar = element("header", "server-bar");
  const inner = element("div", "server-bar__inner");

  const home = element("a", "server-bar__home", { href: "/", "aria-label": "Monnett Reporting home" });
  home.appendChild(element("img", "server-bar__logo", { src: logoUrl, alt: "", "aria-hidden": "true" }));
  const word = element("span", "server-bar__word");
  word.appendChild(document.createTextNode("Monnett "));
  const muted = element("span", "server-bar__word-muted");
  muted.textContent = "Reporting";
  word.appendChild(muted);
  home.appendChild(word);
  inner.appendChild(home);

  inner.appendChild(element("span", "server-bar__divider", { "aria-hidden": "true" }));

  const nav = element("nav", "server-bar__nav", { "aria-label": "Server" });
  LINKS.forEach(({ title, href, active, external }) => {
    const attributes = external ? { href, target: "_blank", rel: "noopener" } : { href };
    const link = element("a", `server-bar__link${active ? " server-bar__link_active" : ""}`, attributes);
    link.textContent = title;
    nav.appendChild(link);
  });
  inner.appendChild(nav);

  const actions = element("div", "server-bar__actions");
  const toggle = element("button", "server-bar__theme", {
    type: "button",
    "aria-label": "Toggle theme",
    title: "Toggle theme",
  });
  toggle.innerHTML = MOON + SUN;
  toggle.addEventListener("click", toggleTheme);
  actions.appendChild(toggle);
  inner.appendChild(actions);

  bar.appendChild(inner);
  return bar;
};

/** Puts the bar at the top of the page. A report that is opened from the disk (file://) has no server: no bar. */
export const mountServerBar = () => {
  const root = document.documentElement;
  if (!/^https?:$/.test(window.location.protocol)) {
    root.setAttribute("data-server-bar", "off");
    return;
  }
  if (document.querySelector(".server-bar")) {
    return;
  }
  document.body.insertBefore(buildBar(), document.body.firstChild);
};

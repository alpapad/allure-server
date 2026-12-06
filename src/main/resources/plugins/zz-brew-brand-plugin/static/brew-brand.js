/* Brew.QA branding — injects logo into Allure sidebar. Idempotent. */
(function () {
  // The icon is next to this script. currentScript is null after the script ran, so read it once here.
  var iconUrl = new URL('favicon.svg', document.currentScript && document.currentScript.src || document.baseURI).href;
  var MARKER = 'brew-brand-link';
  var HOME_URL = '/';

  function buildLink() {
    var a = document.createElement('a');
    a.className = MARKER;
    a.href = HOME_URL;
    a.setAttribute('aria-label', 'Brew.QA home');

    // Badge = canonical mark image. The report zip has favicon.svg in the folder of this script.
    var badge = document.createElement('img');
    badge.className = 'brew-brand-badge';
    badge.setAttribute('aria-hidden', 'true');
    badge.src = iconUrl;
    badge.alt = '';

    var word = document.createElement('span');
    word.className = 'brew-brand-word';
    var brew = document.createTextNode('Brew');
    var dot = document.createElement('span');
    dot.className = 'brew-dot';
    dot.textContent = '.';
    var qa = document.createElement('span');
    qa.className = 'brew-qa';
    qa.textContent = 'QA';
    word.appendChild(brew);
    word.appendChild(dot);
    word.appendChild(qa);

    a.appendChild(badge);
    a.appendChild(word);
    return a;
  }

  function apply(root) {
    var brand = root.querySelector('.side-nav__brand');
    if (!brand) return false;
    if (brand.querySelector('.' + MARKER)) return true;
    while (brand.firstChild) brand.removeChild(brand.firstChild);
    brand.appendChild(buildLink());
    return true;
  }

  function setTabIcon() {
    var link = document.querySelector('link[rel="icon"]');
    if (!link) {
      link = document.createElement('link');
      link.rel = 'icon';
      document.head.appendChild(link);
    }
    link.type = 'image/svg+xml';
    link.href = iconUrl;
  }

  function start() {
    setTabIcon();
    if (apply(document)) return;
    var observer = new MutationObserver(function () {
      if (apply(document)) observer.disconnect();
    });
    observer.observe(document.body, { childList: true, subtree: true });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start);
  } else {
    start();
  }
})();

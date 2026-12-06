/*
 * Live run banner.
 *
 * A live report of an open run has the file data/live-run.json. The file has the run id, the version of this
 * report, the number of results and the time of the render. The banner shows this data. Every 10 seconds it reads
 * ../version.json (the run API of the server) while the page is visible. When a newer version exists, the banner
 * offers a link to reload. When the run is complete, the banner links to the final report and stops the polling.
 *
 * The text always goes in with textContent, never with innerHTML. Plain ES5.
 */
(function () {
    var POLL_MS = 10000;
    var banner = null;
    var textNode = null;
    var linkNode = null;
    var current = null;
    var timer = null;

    function pad(n) {
        return n < 10 ? '0' + n : String(n);
    }

    function clock(iso) {
        var date = new Date(iso);
        if (isNaN(date.getTime())) {
            return '';
        }
        return pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
    }

    function build() {
        banner = document.createElement('div');
        banner.className = 'live-run-banner';
        textNode = document.createElement('span');
        textNode.className = 'live-run-text';
        linkNode = document.createElement('a');
        linkNode.className = 'live-run-link';
        linkNode.style.display = 'none';
        banner.appendChild(textNode);
        banner.appendChild(linkNode);
        document.body.appendChild(banner);
    }

    function show(text, linkText, href) {
        textNode.textContent = text;
        if (linkText) {
            linkNode.textContent = linkText;
            linkNode.setAttribute('href', href);
            linkNode.style.display = '';
        } else {
            linkNode.style.display = 'none';
        }
    }

    function base() {
        return 'Run in progress: ' + current.results + ' results, updated ' + clock(current.renderedAt);
    }

    function fetchJson(url, done, failed) {
        var request = new XMLHttpRequest();
        request.open('GET', url, true);
        request.onreadystatechange = function () {
            if (request.readyState !== 4) {
                return;
            }
            if (request.status === 404 && failed) {
                failed();
                return;
            }
            if (request.status !== 200) {
                return;
            }
            try {
                done(JSON.parse(request.responseText));
            } catch (e) {
                // A bad answer keeps the last text.
            }
        };
        request.send();
    }

    function onVersion(info) {
        if (info.status === 'COMPLETED' && info.reportUrl) {
            show('Run complete.', 'Open the final report', info.reportUrl);
            window.clearInterval(timer);
            return;
        }
        if (info.version > current.version) {
            var more = info.resultsNow - current.results;
            var label = more > 0 ? more + ' new results. Reload' : 'New version. Reload';
            show(base(), label, '../');
        } else if (info.rendering) {
            show(base() + ', updating...');
        } else {
            show(base());
        }
    }

    function onGone() {
        show('Run aborted or expired');
        window.clearInterval(timer);
    }

    function poll() {
        if (document.visibilityState !== 'visible') {
            return;
        }
        fetchJson('../version.json', onVersion, onGone);
    }

    function start(data) {
        current = data;
        build();
        show(base());
        poll();
        timer = window.setInterval(poll, POLL_MS);
    }

    function init() {
        fetchJson('data/live-run.json', start);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();

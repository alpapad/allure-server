/*
 * Shadow DOM HTML attachments.
 *
 * The default viewer of Allure 2 shows a text/html attachment in an iframe. This plugin registers its own viewer for
 * text/html and application/xhtml+xml (allure.api.addAttachmentViewer, which the report checks before its built-in
 * viewers). The viewer reads the attachment and puts it in a shadow root, so that the styles of the attachment and of
 * the report do not mix, and the attachment grows with its content.
 *
 * A shadow root isolates the styles only, not the scripts. So the viewer removes script, iframe, object, embed and
 * base elements, every on* attribute, and each javascript: address before it shows the HTML.
 */
(function () {
    var REMOVED_ELEMENTS = 'script, iframe, frame, frameset, object, embed, base, meta[http-equiv]';
    var ADDRESS_ATTRIBUTES = ['href', 'src', 'action', 'formaction', 'xlink:href'];

    function clean(html) {
        var doc = new DOMParser().parseFromString(html, 'text/html');
        Array.prototype.forEach.call(doc.querySelectorAll(REMOVED_ELEMENTS), function (node) {
            node.remove();
        });
        Array.prototype.forEach.call(doc.querySelectorAll('*'), function (node) {
            Array.prototype.slice.call(node.attributes).forEach(function (attribute) {
                var name = attribute.name.toLowerCase();
                var value = (attribute.value || '').replace(/\s+/g, '').toLowerCase();
                if (name.indexOf('on') === 0) {
                    node.removeAttribute(attribute.name);
                } else if (ADDRESS_ATTRIBUTES.indexOf(name) >= 0 && value.indexOf('javascript:') === 0) {
                    node.removeAttribute(attribute.name);
                }
            });
        });
        // The styles of the head stay: inside the shadow root they apply to the attachment only.
        var styles = Array.prototype.map.call(doc.head.querySelectorAll('style, link[rel="stylesheet"]'), function (node) {
            return node.outerHTML;
        }).join('');
        return styles + doc.body.innerHTML;
    }

    var ShadowHtmlView = Backbone.Marionette.View.extend({
        className: 'shadow-html',
        template: function () {
            return '';
        },
        onRender: function () {
            var host = document.createElement('div');
            host.className = 'shadow-html__host';
            this.el.appendChild(host);
            var root = host.attachShadow({ mode: 'open' });
            root.textContent = 'Loading...';
            var attachment = this.options.attachment;
            var url = this.options.sourceUrl || 'data/attachments/' + encodeURIComponent(attachment.source);
            fetch(url)
                .then(function (response) {
                    if (!response.ok) {
                        throw new Error('HTTP ' + response.status);
                    }
                    return response.text();
                })
                .then(function (html) {
                    // :host and the wrapper keep the margins of the content inside the box, and a wide image
                    // becomes smaller instead of making a horizontal scroll bar.
                    root.innerHTML =
                        '<style>:host{display:block}.shadow-html__content{display:flow-root}' +
                        '.shadow-html__content img{max-width:100%;height:auto}</style>' +
                        '<div class="shadow-html__content">' + clean(html) + '</div>';
                })
                .catch(function (error) {
                    root.textContent = 'The attachment could not be read: ' + error.message;
                });
        }
    });

    ['text/html', 'application/xhtml+xml'].forEach(function (type) {
        allure.api.addAttachmentViewer(type, { View: ShadowHtmlView, icon: 'fa fa-file-code-o' });
    });
})();

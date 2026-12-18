// In the docs page's srcdoc frame, which shares the page's origin, follow the site's dark class and size the frame to the map.
(() => {
  const root = document.documentElement, frame = window.frameElement;
  if (!frame) return;
  const site = frame.ownerDocument.documentElement;
  const follow = () => root.classList.toggle('dark', site.classList.contains('dark'));
  root.classList.add('framed');
  follow();
  new MutationObserver(follow).observe(site, { attributes: true, attributeFilter: ['class'] });
  addEventListener('DOMContentLoaded', () => new ResizeObserver(() => {
    frame.style.height = Math.ceil(document.body.getBoundingClientRect().height) + 'px';
  }).observe(document.body));
})();

// Status only: never return page text, URLs, image data, QR values, or chat contents.
(() => {
  if (document.readyState !== 'complete') return 'LOADING';
  const body = document.body;
  if (!body) return 'EMPTY';
  const visible = (element) => !!(element.offsetWidth && element.offsetHeight && element.getClientRects().length);
  const label = (typeof LUMO_HINTS === 'object' && LUMO_HINTS.listLabel || '').toLowerCase();
  if (label && Array.from(document.querySelectorAll('[aria-label]')).some((element) =>
      visible(element) && (element.getAttribute('aria-label') || '').toLowerCase() === label &&
      element.querySelector('[role="row"],[role="listitem"],[role="gridcell"],li'))) return 'LINKED_LIST';
  // Only inspect visible controls/headings for known interstitials. Do not read message rows.
  const heading = Array.from(document.querySelectorAll('h1,h2,h3,[role="heading"],button,[role="button"]')).slice(0, 30)
    .filter((element) => visible(element) && !element.closest('[role="row"],[role="listitem"],[role="gridcell"]'))
    .map((element) => (element.innerText || '').trim().slice(0, 120)).join(' ');
  if (/update your browser|browser (?:is |isn.t )?(?:not supported|supported)|works with (?:google )?chrome|browser version/i.test(heading)) return 'UNSUPPORTED_BROWSER';
  if (/unable to link|couldn.t link|try to link (?:your|this) device again|linking failed/i.test(heading)) return 'PAIRING_FAILED';
  const qrHint = /\bqr code\b/i.test(heading) || Array.from(document.querySelectorAll('[aria-label],img[alt]')).some((element) =>
    visible(element) && /\bqr code\b/i.test(element.getAttribute('aria-label') || element.getAttribute('alt') || ''));
  const qr = qrHint ? Array.from(document.querySelectorAll('canvas,img[alt],[role="img"][aria-label]')).find((element) =>
      visible(element) && element.offsetWidth >= 100 && Math.abs(element.offsetWidth - element.offsetHeight) <= 12 &&
      (element.tagName === 'CANVAS' || /\bqr code\b/i.test(element.getAttribute('aria-label') || element.getAttribute('alt') || ''))) : null;
  if (qr) {
    const bounds = qr.getBoundingClientRect();
    const viewport = window.visualViewport;
    const left = viewport?.offsetLeft || 0;
    const top = viewport?.offsetTop || 0;
    if (bounds.left >= left + (viewport?.width || window.innerWidth) || bounds.right <= left ||
        bounds.top >= top + (viewport?.height || window.innerHeight) || bounds.bottom <= top) return 'QR_OUTSIDE_VIEWPORT';
    return 'QR_IN_VIEWPORT';
  }
  if (qrHint || /link with phone number|log in to whatsapp|scan.{0,30}code/i.test(heading)) return 'PAIRING_PAGE';
  if (/loading|syncing messages|connecting/i.test(heading)) return 'LOADING';
  if (!heading && !body.querySelector('canvas,svg,img,video')) return 'EMPTY';
  return 'OTHER';
})()

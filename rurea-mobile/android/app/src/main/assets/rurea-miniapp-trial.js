// Runs inside a mini app that is opened out of sight, on a copy of its data (see MiniAppTrialRunner).
// 'look': what a user would see. 'next': the next button that was not pressed yet. 'press': presses it.
// Two steps, so that the name is known when pressing it never comes back.
((step) => {
  const shown = (el) => {
    const box = el.getBoundingClientRect();
    return box.width > 0 && box.height > 0 && getComputedStyle(el).visibility !== 'hidden';
  };
  const words = () => (document.body ? document.body.innerText : '').trim();
  if (step === 'look') {
    const text = words();
    const pictures = [...document.querySelectorAll('canvas,svg,img,button,input,select,textarea,video')].some(shown);
    return {text: text.slice(0, 400), empty: !text && !pictures, odd: (text.match(/\bundefined\b|\bNaN\b|\[object Object\]/) || [''])[0]};
  }

  if (step === 'press') {
    window.__rureaNext.click();
    return {};
  }

  const pressed = (window.__rureaPressed = window.__rureaPressed || new Set());
  // An empty form often stops at "please fill this in", and the real work behind it would never be tried.
  const today = new Date().toISOString();
  const sample = {number: '1', range: '', date: today.slice(0, 10), time: '08:00', month: today.slice(0, 7), 'datetime-local': today.slice(0, 16), email: 'a@example.com', url: 'https://example.com'};
  for (const field of document.querySelectorAll('input,textarea')) {
    if (field.value || !shown(field) || field.readOnly || field.disabled || /^(button|submit|reset|checkbox|radio|file|color|hidden|image)$/.test(field.type)) continue;
    field.value = field.type in sample ? sample[field.type] : '试试';
    for (const name of ['input', 'change']) field.dispatchEvent(new Event(name, {bubbles: true}));
  }
  for (const el of document.querySelectorAll('button,[role=button],[onclick],input[type=button],input[type=submit],summary')) {
    if (el.disabled || !shown(el)) continue;
    const name = String(el.getAttribute('aria-label') || el.innerText || el.value || el.tagName.toLowerCase()).trim().replace(/\s+/g, ' ').slice(0, 24);
    // The days of a calendar or the rows of a list are one kind of button.
    const kind = el.tagName + '|' + (el.getAttribute('onclick') || '').replace(/\(.*/s, '') + '|' + name.replace(/\d+/g, '#');
    if (pressed.has(kind)) continue;
    pressed.add(kind);
    window.__rureaNext = el;
    return {next: name};
  }
  return {next: null};
})

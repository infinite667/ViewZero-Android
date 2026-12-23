// Looks at the forms of the page in front, and answers with what they are. Nothing stays behind
// in the page. FILL is null, or what to fill in: the origin that it is for, a name, a password.
((FILL, FRESH) => {
  if (!/^https?:$/.test(location.protocol)) return null;
  if (FILL && location.origin !== FILL[0]) return null;
  const shown = e => e.isConnected && !e.disabled && e.offsetWidth > 1 && e.offsetHeight > 1 && getComputedStyle(e).visibility !== "hidden";
  let at = document.activeElement;
  while (at?.shadowRoot?.activeElement) at = at.shadowRoot.activeElement;
  const root = at?.getRootNode?.() || document;
  const inputs = where => [...where.querySelectorAll("input")].filter(shown);
  const all = root === document ? inputs(document) : [...inputs(document), ...inputs(root)];
  const about = e => `${e.autocomplete} ${e.name} ${e.id} ${e.placeholder}`.toLowerCase();
  const list = all.filter(e => e.type === "password" || (e.type === "text" && /current-password|new-password/.test(e.autocomplete)));
  const user = secret => {
    const near = (secret ? inputs(secret.form || secret.getRootNode()) : all)
      .filter(e => /^(text|email|tel)$/.test(e.type) && !list.includes(e) && !/search|otp|one-time|captcha|coupon/.test(about(e)));
    const before = secret ? near.filter(e => e.compareDocumentPosition(secret) & 4) : near;
    const named = before.filter(e => /user|e-?mail|login|account|identifier/.test(about(e)) || e.type === "email");
    return named.at(-1) || (secret ? before.at(-1) : undefined);
  };
  const fresh = list.filter(e => /new-password/.test(e.autocomplete));
  const name = user(list[0]);
  if (FILL) {
    const set = (e, value) => {
      e.focus();
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(e, value);
      e.dispatchEvent(new InputEvent("input", { bubbles: true, composed: true, inputType: "insertReplacementText" }));
      e.dispatchEvent(new Event("change", { bubbles: true }));
    };
    if (FRESH) (fresh.length ? fresh : list.length > 2 ? list.slice(1) : list).forEach(e => set(e, FILL[2]));
    else {
      if (name && FILL[1]) set(name, FILL[1]);
      if (list[0]) set(list[0], FILL[2]);
    }
    return { ok: !!(list.length || name) };
  }
  // A form for signing in. A field for a newsletter or a new password is not one.
  const enter = list.length ? list.length === 1 && !fresh.length
    : !!name && (/username|webauthn/.test(name.autocomplete) || /user|login|account|identifier/.test(`${name.name} ${name.id}`.toLowerCase())
      || /log-?in|sign-?in|auth|sso|session/i.test(location.host + location.pathname));
  // A form for a new password has the old one first and the new one twice.
  const full = list.filter(e => e.value);
  const pick = full.find(e => fresh.includes(e)) || full[full.length > 1 ? 1 : 0];
  return { o: location.origin, f: list.length ? 2 : name ? 1 : 0, s: enter, n: fresh.length > 0 || list.length > 1, u: name?.value || "", p: pick?.value || "" };
})

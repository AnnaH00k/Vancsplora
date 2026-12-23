// The code comes after the # in the address, which browsers never send to the website.
(function () {
  'use strict';

  // Like InviteCode in the app: 20 letters and digits, none that look like others.
  function read(text) {
    const code = text.replace(/^#/, '').toUpperCase().replace(/[-\s]/g, '');
    return /^[A-HJ-NP-Z2-9]{20}$/.test(code) ? code : null;
  }

  function show() {
    const code = read(location.hash);
    document.getElementById('invitation').hidden = code === null;
    document.getElementById('nothing').hidden = code !== null;
    if (code === null) return;
    const words = code.match(/.{4}/g).join('-');
    document.getElementById('code').textContent = words;
    document.getElementById('open').href = 'vancsplora://join/' + code;
    const copy = document.getElementById('copy');
    copy.textContent = 'Copy the code';
    copy.onclick = function () {
      const done = function (worked) { copy.textContent = worked ? 'Copied' : 'Please select the code and copy it'; };
      if (!navigator.clipboard) return done(false);
      navigator.clipboard.writeText(words).then(function () { done(true); }, function () { done(false); });
    };
  }

  addEventListener('hashchange', show);
  show();
})();

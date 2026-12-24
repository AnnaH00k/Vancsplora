// Light or dark as chosen in the settings, before the app has loaded. "look" is the key Saved.kt keeps it under.
try {
  document.documentElement.dataset.look = localStorage.getItem('look') || 'System';
} catch (_) {
  // Storage is blocked. Then the page follows the device.
}

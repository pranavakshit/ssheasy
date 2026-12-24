(function () {
  try {
    var v = localStorage.getItem('easyssh_theme');
    if (v === 'light' || v === 'dark') {
      var meta = document.querySelector('meta[name="color-scheme"]');
      if (meta) meta.content = v;
    }
  } catch (e) {}
})();

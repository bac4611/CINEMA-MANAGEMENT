(function () {
    const badge = document.querySelector('[data-count-url]');
    if (!badge) return;
    fetch(badge.dataset.countUrl, {headers: {Accept: 'application/json'}})
        .then(response => response.ok ? response.json() : {count: 0})
        .then(result => {
            if (!result.count) return;
            badge.textContent = result.count > 99 ? '99+' : result.count;
            badge.setAttribute('aria-label', result.count + ' khoản tiền cần xử lý');
            badge.hidden = false;
        })
        .catch(() => { });
})();

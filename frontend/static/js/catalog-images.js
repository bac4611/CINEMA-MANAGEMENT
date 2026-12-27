(() => {
    const fallback = '/images/posters/placeholder.svg';
    function replaceBrokenPoster(image) {
        if (image.dataset.fallbackApplied) return;
        image.dataset.fallbackApplied = 'true';
        image.removeAttribute('srcset');
        image.src = fallback;
    }

    // Image errors do not bubble. The capture listener also handles lazy-loaded cards.
    document.addEventListener('error', event => {
        const image = event.target;
        if (image instanceof HTMLImageElement && image.hasAttribute('data-catalog-poster')) {
            replaceBrokenPoster(image);
        }
    }, true);
    document.querySelectorAll('img[data-catalog-poster][src]').forEach(image => {
        if (image.complete && image.naturalWidth === 0) replaceBrokenPoster(image);
    });

    window.loadCatalogSlideImages = slide => {
        slide.querySelectorAll('img[data-slide-poster]').forEach(image => {
            image.src = image.dataset.slidePoster;
            image.removeAttribute('data-slide-poster');
        });
    };
})();
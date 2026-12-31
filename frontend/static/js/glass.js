// Bends what is behind the edge of every .cosmos-glass panel, like thick glass. Without this file the glass is only clear.
(() => {
    // Safari and Firefox read a drawn filter for the backdrop but do not show it.
    if (!navigator.userAgentData?.brands.some(({brand}) => brand === 'Chromium') || !window.ResizeObserver) return;
    const CORNER = 26, RIM = 30, WAIT = 150;

    /** The picture that tells the filter where to look: red moves a point sideways, green up and down. */
    function draw(width, height) {
        const canvas = document.createElement('canvas');
        canvas.width = width;
        canvas.height = height;
        const context = canvas.getContext('2d');
        if (!context) return null;
        // How far a point is outside the rounded panel; negative inside.
        const distance = (x, y) => {
            const right = Math.abs(x - width / 2) - width / 2 + CORNER, below = Math.abs(y - height / 2) - height / 2 + CORNER;
            return Math.hypot(Math.max(right, 0), Math.max(below, 0)) + Math.min(Math.max(right, below), 0) - CORNER;
        };
        const map = context.createImageData(width, height);
        for (let row = 0; row < height; row++) {
            for (let column = 0; column < width; column++) {
                const x = column + .5, y = row + .5, at = (row * width + column) * 4;
                const strength = Math.max(0, 1 + distance(x, y) / RIM) ** 2;
                let red = 128, green = 128;
                if (strength > 0) {
                    const across = distance(x + 1, y) - distance(x - 1, y), down = distance(x, y + 1) - distance(x, y - 1);
                    const length = Math.hypot(across, down) || 1;
                    red -= 127 * strength * across / length;
                    green -= 127 * strength * down / length;
                }
                map.data.set([red, green, 128, 255], at);
            }
        }
        context.putImageData(map, 0, 0);
        return canvas.toDataURL();
    }

    document.querySelectorAll('.cosmos-glass').forEach((panel, index) => {
        const id = `cosmos-lens-${index}`;
        let size = '', timer;

        function bend() {
            const width = panel.offsetWidth, height = panel.offsetHeight;
            if (!width || !height || size === `${width}x${height}`) return;
            const map = draw(width, height);
            if (!map) return;
            document.getElementById(id)?.closest('svg').remove();
            document.body.insertAdjacentHTML('beforeend', `<svg width="0" height="0" style="position:absolute" aria-hidden="true"><filter id="${id}" x="0" y="0" width="${width}" height="${height}" filterUnits="userSpaceOnUse" primitiveUnits="userSpaceOnUse" color-interpolation-filters="sRGB"><feImage href="${map}" x="0" y="0" width="${width}" height="${height}" result="map"/><feDisplacementMap in="SourceGraphic" in2="map" scale="90" xChannelSelector="R" yChannelSelector="G"/></filter></svg>`);
            size = `${width}x${height}`;
            panel.style.setProperty('--lens', `url(#${id})`);
            panel.classList.add('has-lens');
        }

        // Also reports when the panel is opened. Later changes wait until the size has settled.
        new ResizeObserver(() => {
            clearTimeout(timer);
            if (size) timer = setTimeout(bend, WAIT);
            else bend();
        }).observe(panel);
    });
})();

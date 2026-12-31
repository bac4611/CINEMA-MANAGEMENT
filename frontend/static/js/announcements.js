// The bell with the latest announcements. The list is the same for everybody; what was read is kept in this browser.
(() => {
    const root = document.querySelector('[data-announcements]');
    if (!root) return;
    const button = root.querySelector('[data-bell-button]'), panel = root.querySelector('[data-bell-panel]');
    const count = root.querySelector('[data-bell-count]'), list = root.querySelector('[data-bell-list]');
    const CACHE = 'cosmos.announcements', READ = 'cosmos.announcements-read', FRESH = 60000;
    const store = {
        get(area, key) { try { return JSON.parse(area.getItem(key)); } catch (error) { return null; } },
        set(area, key, value) { try { area.setItem(key, JSON.stringify(value)); } catch (error) { /* Private mode. */ } }
    };
    // Safari and Firefox read a drawn filter for the backdrop but do not show it: there the glass stays without a lens.
    const canBend = navigator.userAgentData?.brands.some(({brand}) => brand === 'Chromium') ?? false;
    let items = [], lens = '';
    const lastRead = () => Number(store.get(localStorage, READ)) || 0;

    const newest = () => Math.max(0, ...items.map(item => item.id));

    function element(tag, className, text) {
        const result = document.createElement(tag);
        if (className) result.className = className;
        if (text) result.textContent = text;
        return result;
    }

    function render() {
        const read = lastRead(), unread = items.filter(item => item.id > read).length;
        root.hidden = items.length === 0;
        count.hidden = unread === 0;
        count.textContent = unread > 9 ? '9+' : String(unread);
        button.setAttribute('aria-label', unread ? `Thông báo, ${unread} chưa đọc` : 'Thông báo');
        root.querySelector('[data-bell-read]').hidden = unread === 0;
        button.classList.toggle('is-ringing', unread > 0);
        list.replaceChildren(...items.map(item => {
            const row = element('li', item.id > read ? 'is-unread' : '');
            row.append(element('strong', '', item.title), element('p', '', item.body));
            const foot = element('small', '', item.publishedAt);
            // Only pages of this website.
            if (item.linkPath && /^\/[^/\\]/.test(item.linkPath)) {
                const link = element('a', '', item.linkLabel);
                link.href = item.linkPath;
                foot.append(' · ', link);
            }
            row.append(foot);
            return row;
        }));
    }

    /** Bends what is behind the edge of the panel like thick glass: red moves a point sideways, green up and down. */
    function bend() {
        const width = panel.offsetWidth, height = panel.offsetHeight, size = `${width}x${height}`;
        if (!canBend || panel.hidden || size === lens) return;
        const corner = 26, rim = 30, canvas = document.createElement('canvas');
        canvas.width = width;
        canvas.height = height;
        const context = canvas.getContext('2d');
        if (!context) return;
        // How far a point is outside the rounded panel; negative inside.
        const distance = (x, y) => {
            const right = Math.abs(x - width / 2) - width / 2 + corner, below = Math.abs(y - height / 2) - height / 2 + corner;
            return Math.hypot(Math.max(right, 0), Math.max(below, 0)) + Math.min(Math.max(right, below), 0) - corner;
        };
        const map = context.createImageData(width, height);
        for (let row = 0; row < height; row++) {
            for (let column = 0; column < width; column++) {
                const x = column + .5, y = row + .5, at = (row * width + column) * 4;
                const strength = Math.max(0, 1 + distance(x, y) / rim) ** 2;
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
        document.getElementById('cosmos-bell-lens')?.closest('svg').remove();
        root.insertAdjacentHTML('beforeend', `<svg width="0" height="0" style="position:absolute" aria-hidden="true"><filter id="cosmos-bell-lens" x="0" y="0" width="${width}" height="${height}" filterUnits="userSpaceOnUse" primitiveUnits="userSpaceOnUse" color-interpolation-filters="sRGB"><feImage href="${canvas.toDataURL()}" x="0" y="0" width="${width}" height="${height}" result="map"/><feDisplacementMap in="SourceGraphic" in2="map" scale="90" xChannelSelector="R" yChannelSelector="G"/></filter></svg>`);
        lens = size;
        panel.classList.add('has-lens');
    }

    function toggle(open) {
        panel.hidden = !open;
        button.setAttribute('aria-expanded', String(open));
        bend();
    }

    async function load() {
        const cached = store.get(sessionStorage, CACHE);
        if (cached && Date.now() - cached.at < FRESH && Date.now() >= cached.at) {
            items = cached.items;
            return render();
        }
        try {
            const response = await fetch(root.dataset.url, {headers: {Accept: 'application/json'}});
            if (!response.ok) return;
            items = await response.json();
            store.set(sessionStorage, CACHE, {at: Date.now(), items});
            render();
        } catch (error) { /* The page works without announcements. */ }
    }

    button.addEventListener('click', () => toggle(panel.hidden));
    root.querySelector('[data-bell-read]').addEventListener('click', () => {
        store.set(localStorage, READ, Math.max(lastRead(), newest()));
        render();
        bend();
        button.focus();
    });
    window.addEventListener('resize', bend);
    document.addEventListener('click', event => { if (!root.contains(event.target)) toggle(false); });
    document.addEventListener('keydown', event => {
        if (event.key !== 'Escape' || panel.hidden) return;
        toggle(false);
        button.focus();
    });
    load();
})();

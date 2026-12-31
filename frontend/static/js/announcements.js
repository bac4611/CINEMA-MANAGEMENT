// The bell with the latest announcements. The list is the same for everybody; what was read is kept in this browser.
(() => {
    const root = document.querySelector('[data-announcements]');
    if (!root) return;
    const button = root.querySelector('[data-bell-button]'), panel = root.querySelector('[data-bell-panel]');
    const count = root.querySelector('[data-bell-count]'), list = root.querySelector('[data-bell-list]');
    const CACHE = 'cosmos.announcements', READ = 'cosmos.announcements-read', SEEN = 'cosmos.announcements-seen', FRESH = 60000;
    const store = {
        get(area, key) { try { return JSON.parse(area.getItem(key)); } catch (error) { return null; } },
        set(area, key, value) { try { area.setItem(key, JSON.stringify(value)); } catch (error) { /* Private mode. */ } }
    };
    let items = [];
    const lastRead = () => Number(store.get(localStorage, READ)) || 0;

    const newest = () => Math.max(0, ...items.map(item => item.id));

    /** Until the list has been opened once; the number stays until everything is marked as read. */
    function ring() {
        const known = Math.max(lastRead(), Number(store.get(localStorage, SEEN)) || 0);
        button.classList.toggle('is-ringing', panel.hidden && newest() > known);
    }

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
        ring();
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

    function toggle(open) {
        panel.hidden = !open;
        button.setAttribute('aria-expanded', String(open));
        if (open) store.set(localStorage, SEEN, newest());
        ring();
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
        button.focus();
    });
    document.addEventListener('click', event => { if (!root.contains(event.target)) toggle(false); });
    document.addEventListener('keydown', event => {
        if (event.key !== 'Escape' || panel.hidden) return;
        toggle(false);
        button.focus();
    });
    load();
})();

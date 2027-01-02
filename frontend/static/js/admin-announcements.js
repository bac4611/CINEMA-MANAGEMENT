// Shows the email while the admin is writing it. The frame has no scripts and the server escapes all text.
(() => {
    const form = document.querySelector('[data-announcement-form]');
    const frame = document.querySelector('[data-announcement-preview]');
    if (!form || !frame) return;
    let timer, request;

    async function update() {
        request?.abort();
        // The server would only answer that something is missing.
        if (!form.elements.title.value.trim() || !form.elements.body.value.trim()) {
            frame.srcdoc = '<body style="margin:40px;color:#b5a69b;font:22px/1.6 Arial">Nhập tiêu đề và nội dung để xem trước email.</body>';
            return;
        }
        const current = request = new AbortController();
        const fields = new URLSearchParams(new FormData(form));
        fields.delete('recipientIds'); // Can be long and changes nothing in the email.
        try {
            const response = await fetch(form.dataset.previewUrl, {
                method: 'POST', body: fields, signal: current.signal
            });
            if (response.ok) frame.srcdoc = await response.text();
            else if (response.status === 422) frame.srcdoc = '<body style="margin:40px;color:#b5a69b;font:22px/1.6 Arial">Có ô chưa đúng. Sửa xong sẽ xem trước được email.</body>';
        } catch (error) { /* Replaced by a newer one, or offline: keep the last preview. */ }
    }

    form.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(update, 400); });
    update();
})();

// The list of customers. Only two hidden fields are sent: everybody, or the numbers of the chosen customers.
(() => {
    const box = document.querySelector('[data-recipients]');
    const form = box?.closest('form');
    if (!form) return;
    const find = name => box.querySelector(`[data-${name}]`);
    const audience = form.elements.audience, ids = form.elements.recipientIds, byEmail = form.querySelector('input[type=checkbox][name=byEmail]');
    const people = find('people'), all = find('everyone'), search = find('search'), failed = find('recipients-failed');
    const chosen = new Set(ids.value.split(',').filter(Boolean).map(Number));
    let everyone = audience.value === 'ALL', rows = null, loading = false;

    const plain = text => text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/đ/gi, 'd').toLowerCase();
    const mayReceive = account => account.active && !(account.refused && form.elements.kind.value === 'EVENT');

    function row(account) {
        const label = document.createElement('label'), input = document.createElement('input');
        const who = document.createElement('span'), name = document.createElement('b'), email = document.createElement('span');
        const tags = document.createElement('span');
        label.className = 'ann__person'; who.className = 'ann__who'; tags.className = 'ann__tags';
        input.type = 'checkbox';
        name.textContent = account.name; email.textContent = account.email;
        who.append(name, email);
        const add = (text, bad) => {
            const tag = document.createElement('div');
            tag.textContent = text;
            if (bad) tag.className = 'is-bad';
            tags.append(tag);
        };
        if (account.google) add('Google');
        if (account.buyer) add('Đã mua vé');
        if (!account.active) add('Đã khóa', true);
        if (account.refused) add('Đã ngừng nhận quảng cáo', true);
        if (!account.confirmed) add('Chưa xác nhận email', true);
        label.append(input, who, tags);
        input.addEventListener('change', () => {
            if (everyone) choose(mayReceive);
            if (input.checked) chosen.add(account.id); else chosen.delete(account.id);
            const possible = rows.filter(other => mayReceive(other.account));
            everyone = possible.every(other => chosen.has(other.account.id));
            show();
        });
        return {account, label, input, text: plain([account.name, account.email, account.google ? 'google' : ''].join(' '))};
    }

    function choose(test) {
        everyone = false;
        chosen.clear();
        rows.forEach(({account}) => { if (mayReceive(account) && test(account)) chosen.add(account.id); });
    }

    function show() {
        let count = 0, possible = 0;
        for (const {account, input} of rows) {
            input.disabled = !mayReceive(account);
            input.checked = !input.disabled && (everyone || chosen.has(account.id));
            if (!input.disabled) possible++;
            if (input.checked) count++;
        }
        all.disabled = possible === 0;
        all.checked = possible > 0 && count === possible;
        all.indeterminate = count > 0 && count < possible;
        find('count').textContent = `Đã chọn ${count}/${rows.length} khách`;
        audience.value = everyone ? 'ALL' : 'SELECTED';
        ids.value = everyone ? '' : rows.filter(({input}) => input.checked).map(({account}) => account.id).join(',');
    }

    async function load() {
        box.hidden = !byEmail.checked;
        if (box.hidden || rows || loading) return;
        loading = true;
        failed.hidden = true;
        find('recipients-loading').hidden = false;
        try {
            const response = await fetch(box.dataset.customersUrl, {headers: {Accept: 'application/json'}});
            if (!response.ok || response.redirected) throw new Error(String(response.status));
            rows = (await response.json()).map(row);
            people.replaceChildren(...rows.map(({label}) => label));
            find('buyers').hidden = !rows.some(({account}) => account.buyer);
            find('drop-unconfirmed').hidden = rows.every(({account}) => account.confirmed);
            find('recipients-list').hidden = false;
            find('everyone-label').textContent = `Tất cả khách (${rows.length})`;
            show();
        } catch (error) {
            failed.hidden = false;
        } finally {
            loading = false;
            find('recipients-loading').hidden = true;
        }
    }

    all.addEventListener('change', () => { choose(() => all.checked); everyone = all.checked; show(); });
    // The review comes next, so nothing is sent by this button alone.
    form.querySelector('[data-send-everyone]').addEventListener('click', () => {
        byEmail.checked = everyone = true;
        audience.value = 'ALL';
        ids.value = '';
        if (rows) show();
        load();
    });
    find('buyers').addEventListener('click', () => { choose(account => account.buyer); show(); });
    find('drop-unconfirmed').addEventListener('click', () => {
        const before = everyone, kept = new Set(chosen);
        choose(account => account.confirmed && (before || kept.has(account.id)));
        show();
    });
    search.addEventListener('input', event => {
        event.stopPropagation(); // Searching does not change the email.
        const words = plain(search.value.trim());
        rows.forEach(({label, text}) => { label.hidden = !text.includes(words); });
    });
    search.addEventListener('keydown', event => { if (event.key === 'Enter') event.preventDefault(); });
    form.querySelectorAll('[name=kind]').forEach(input => input.addEventListener('change', () => { if (rows) show(); }));
    failed.querySelector('button').addEventListener('click', load);
    byEmail.addEventListener('change', load);
    load();
})();

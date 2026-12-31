(() => {
    const form = document.getElementById('concessionForm');
    if (!form) return;
    const cards = [...document.querySelectorAll('.concession-item')];
    const error = document.getElementById('comboError');
    const summary = document.getElementById('selectedCombos');
    const submit = form.querySelector('button');
    const ticketTotal = Number(document.querySelector('[data-ticket-total]').dataset.ticketTotal);
    const money = n => new Intl.NumberFormat('vi-VN', {style:'currency',currency:'VND'}).format(n);
    // "wanted" is what the customer sees; "saved" is what the server last confirmed.
    const items = cards.map(card => {
        const quantity = Number(card.querySelector('[data-quantity]').textContent);
        return {card, wanted: quantity, saved: quantity};
    });
    const submitText = submit.textContent;
    let saving = false;
    let submitWhenSaved = false;
    function render() {
        let total = 0;
        summary.replaceChildren();
        items.forEach(({card, wanted: quantity}) => {
            card.querySelector('[data-quantity]').textContent = quantity;
            const stock = Number(card.dataset.stock);
            const label = card.querySelector('.stock-label');
            label.textContent = stock ? 'Còn ' + stock + ' phần' : 'Tạm hết hàng';
            label.classList.toggle('is-empty', stock === 0);
            card.classList.toggle('is-selected', quantity > 0);
            card.querySelector('[data-change="-1"]').disabled = submitWhenSaved || quantity <= 0;
            card.querySelector('[data-change="1"]').disabled = submitWhenSaved || quantity >= Math.min(stock, 10);
            if (!quantity) return;
            const amount = quantity * Number(card.dataset.price);
            total += amount;
            const row = document.createElement('div'), name = document.createElement('span'), price = document.createElement('strong');
            row.className = 'addons-selected-line';
            name.textContent = card.dataset.name + ' × ' + quantity;
            price.textContent = money(amount);
            row.append(name, price);
            summary.append(row);
        });
        if (!summary.children.length) {
            const empty = document.createElement('p');
            empty.textContent = 'Chưa chọn món. Bạn có thể tiếp tục với vé đã chọn.';
            summary.append(empty);
        }
        document.getElementById('concessionSubtotal').textContent = money(total);
        document.getElementById('grandTotal').textContent = money(ticketTotal + total);
        submit.disabled = submitWhenSaved;
        submit.textContent = submitWhenSaved ? 'Đang lưu món…' : submitText;
    }
    async function send(item) {
        const body = new URLSearchParams({comboId: item.card.dataset.comboId, change: item.wanted - item.saved});
        const csrf = form.querySelector('input[name="_csrf"]');
        if (csrf) body.append(csrf.name, csrf.value);
        let response;
        try {
            response = await fetch(form.dataset.updateUrl, {method: 'POST', body, headers: {Accept: 'application/json'}});
        } catch (failure) {
            throw new Error('Không thể kết nối tới máy chủ.');
        }
        const result = await response.json().catch(() => ({}));
        if (Number.isInteger(result.stockQuantity)) item.card.dataset.stock = result.stockQuantity;
        if (Number.isInteger(result.quantity)) item.saved = result.quantity;
        if (!response.ok || !Number.isInteger(result.quantity)) throw new Error(result.message || 'Không thể cập nhật combo.');
    }
    // One request at a time; clicks made meanwhile are sent together as one change.
    async function save() {
        if (saving) return;
        saving = true;
        for (let item; (item = items.find(({wanted, saved}) => wanted !== saved));) {
            try {
                await send(item);
            } catch (failure) {
                // Go back to what the server last confirmed, and let the customer look before moving on.
                item.wanted = item.saved;
                submitWhenSaved = false;
                error.textContent = failure.message;
                error.hidden = false;
            }
            render();
        }
        saving = false;
        if (submitWhenSaved) form.submit();
    }
    items.forEach(item => item.card.querySelectorAll('[data-change]').forEach(button => button.addEventListener('click', () => {
        const wanted = item.wanted + Number(button.dataset.change);
        if (submitWhenSaved || wanted < 0 || wanted > Math.min(Number(item.card.dataset.stock), 10)) return;
        error.hidden = true;
        item.wanted = wanted;
        render();
        save();
    })));
    form.addEventListener('submit', event => {
        if (!saving) return;
        event.preventDefault();
        submitWhenSaved = true;
        render();
    });
    // The browser may bring the page back from its cache after "Back"; make the button usable again.
    window.addEventListener('pageshow', event => {
        if (event.persisted) { submitWhenSaved = false; render(); }
    });
    render();
})();

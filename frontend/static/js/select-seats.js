(() => {
    const form = document.getElementById('seatForm');
    if (!form) return;
    const seats = [...form.querySelectorAll('.seat-btn')];
    const confirmButtons = form.querySelectorAll('[data-seat-confirm]');
    const totals = form.querySelectorAll('[data-seat-total]');
    const list = document.getElementById('selectedSeatsList');
    const error = document.getElementById('seatError');
    const money = value => new Intl.NumberFormat('vi-VN').format(value) + ' ₫';
    const maximum = 5;
    // "selected" is what the customer wants; "saved" holds the seats the server has confirmed.
    const saved = new Set(seats.filter(seat => seat.classList.contains('selected')));
    const wants = seat => seat.classList.contains('selected');
    let saving = false;
    let submitWhenSaved = false;

    function render() {
        const selected = seats.filter(seat => seat.classList.contains('selected'));
        const total = money(selected.reduce((sum, seat) => sum + Number(seat.dataset.price), 0));
        list.replaceChildren(...selected.map(seat => {
            const line = document.createElement('div'), label = document.createElement('span'), price = document.createElement('strong');
            label.textContent = `Ghế ${seat.dataset.seatCode}, ${seat.dataset.seatKind}`;
            price.textContent = money(Number(seat.dataset.price));
            line.append(label, price);
            return line;
        }));
        if (!selected.length) {
            const empty = document.createElement('em');
            empty.textContent = 'Chọn ghế trên sơ đồ.';
            list.append(empty);
        }
        document.getElementById('seatCount').textContent = `Ghế đã chọn (${selected.length}/5)`;
        document.getElementById('seatBarCodes').textContent = selected.length
            ? 'Ghế ' + selected.map(seat => seat.dataset.seatCode).join(', ') : 'Chưa chọn ghế';
        totals.forEach(element => { element.textContent = total; });
        confirmButtons.forEach(button => {
            button.disabled = submitWhenSaved || selected.length === 0;
            button.textContent = submitWhenSaved ? 'Đang giữ ghế…' : 'Tiếp tục';
        });
    }

    function show(message) {
        error.textContent = message;
        error.hidden = !message;
    }

    async function send(seat, select) {
        const body = new URLSearchParams({seatId: seat.dataset.seatId, select: String(select)});
        const csrf = form.querySelector('input[name="_csrf"]');
        if (csrf) body.append(csrf.name, csrf.value);
        let response;
        try {
            response = await fetch(form.dataset.holdUrl, {method: 'POST', body, headers: {Accept: 'application/json'}});
        } catch (failure) {
            throw new Error('Không thể kết nối tới máy chủ để giữ ghế.');
        }
        const result = await response.json().catch(() => ({}));
        if (response.status === 409 && /^ghế/i.test(result.message || '')) seat.classList.add('occupied');
        if (!response.ok || typeof result.selected !== 'boolean') throw new Error(result.message || 'Không thể cập nhật ghế.');
        return result.selected;
    }

    // One request at a time, because the server handles a customer's seats in turn anyway.
    // Seats given back go first so they never count against the limit.
    async function save() {
        if (saving) return;
        saving = true;
        for (;;) {
            const changed = seats.filter(seat => wants(seat) !== saved.has(seat));
            const seat = changed.find(item => !wants(item)) || changed[0];
            if (!seat) break;
            seat.setAttribute('aria-busy', 'true');
            const select = wants(seat);
            try {
                if (await send(seat, select)) saved.add(seat); else saved.delete(seat);
            } catch (failure) {
                // Go back to what the server last confirmed, and let the customer look before moving on.
                seat.classList.toggle('selected', saved.has(seat));
                seat.disabled = seat.classList.contains('occupied');
                submitWhenSaved = false;
                show(failure.message);
            }
            seat.removeAttribute('aria-busy');
            seat.setAttribute('aria-pressed', String(wants(seat)));
            render();
        }
        saving = false;
        if (submitWhenSaved) form.submit();
    }

    seats.filter(seat => !seat.disabled).forEach(seat => seat.addEventListener('click', () => {
        if (submitWhenSaved) return;
        if (!wants(seat) && seats.filter(wants).length >= maximum) {
            show(`Chỉ được chọn tối đa ${maximum} ghế.`);
            return;
        }
        show('');
        seat.classList.toggle('selected');
        seat.setAttribute('aria-pressed', String(wants(seat)));
        render();
        save();
    }));
    form.addEventListener('submit', event => {
        if (!seats.some(wants)) { event.preventDefault(); return; }
        if (!saving) return;
        event.preventDefault();
        submitWhenSaved = true;
        render();
    });
    // The browser may bring the page back from its cache after "Back"; make the button usable again.
    window.addEventListener('pageshow', () => { submitWhenSaved = false; render(); });
    render();
})();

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
    const live = document.getElementById('seatLive');
    let stream, retry, fallback, watchdog, fetchController;
    let generation = 0, failures = 0;
    let stopped = false, refreshNeeded = false;

    function announce(message, online = false) {
        if (live.textContent !== message) live.textContent = message;
        live.classList.toggle('online', online);
    }

    // One complete snapshot per event. A POST in flight owns the local choices until it settles.
    function reconcile(state) {
        if (saving) {
            refreshNeeded = true;
            return;
        }
        const sold = new Set(state.sold), held = new Set(state.held), mine = new Set(state.mine);
        let changed = false;
        for (const seat of seats) {
            const id = Number(seat.dataset.seatId);
            const occupied = sold.has(id) || held.has(id);
            const selected = !occupied && mine.has(id);
            if (saved.has(seat) && occupied) show('Ghế ' + seat.dataset.seatCode + ' không còn trống. Vui lòng kiểm tra lại.');
            if (selected !== saved.has(seat)) changed = true;
            if (selected) saved.add(seat); else saved.delete(seat);
            seat.classList.toggle('selected', selected);
            seat.classList.toggle('occupied', occupied);
            seat.classList.toggle('held', held.has(id));
            seat.disabled = occupied;
            seat.setAttribute('aria-pressed', String(selected));
            const label = sold.has(id) ? 'đã bán' : held.has(id) ? 'đang được giữ' : selected ? 'bạn đang chọn' : 'còn trống';
            seat.setAttribute('aria-label', 'Ghế ' + seat.dataset.seatCode + ', ' + seat.dataset.seatKind + ', ' + label);
        }
        if (changed) render();
    }

    function disconnect() {
        generation++;
        stream?.close();
        stream = null;
        fetchController?.abort();
        clearTimeout(retry);
        clearTimeout(fallback);
        clearTimeout(watchdog);
    }

    function invalidSession() {
        stopped = true;
        disconnect();
        announce('Phiên chọn ghế đã kết thúc');
        show('Phiên đặt vé đã thay đổi hoặc hết hạn. Vui lòng mở lại lịch chiếu.');
        seats.forEach(seat => { seat.disabled = true; });
        confirmButtons.forEach(button => { button.disabled = true; });
    }

    async function snapshot() {
        if (document.hidden || stopped) return;
        fetchController?.abort();
        const controller = new AbortController();
        fetchController = controller;
        const current = ++generation;
        const timeout = setTimeout(() => controller.abort(), 7000);
        try {
            const response = await fetch(form.dataset.snapshotUrl, {
                headers: {Accept: 'application/json'}, cache: 'no-store', signal: controller.signal
            });
            if (current !== generation) return;
            if (response.redirected || [401, 403, 410].includes(response.status)) return invalidSession();
            if (!response.ok) throw new Error();
            const state = await response.json();
            if (current === generation) reconcile(state);
        } catch {
            if (current === generation) announce('Đang kết nối lại');
        } finally {
            clearTimeout(timeout);
        }
    }

    function reconnect() {
        disconnect();
        if (stopped || document.hidden) return;
        announce('Đang kết nối lại');
        failures++;
        const wait = Math.min(60000, 2000 * 2 ** Math.min(5, failures - 1));
        if (window.EventSource) retry = setTimeout(connect, wait + Math.random() * 1500);
        async function poll() {
            if (!failures || stopped || document.hidden) return;
            await snapshot();
            if (failures && !document.hidden && !stopped) {
                fallback = setTimeout(poll, 10000 + Math.random() * 5000);
            }
        }
        poll();
    }

    function connect() {
        if (stopped || document.hidden || stream) return;
        if (!window.EventSource) return reconnect();
        const url = new URL(form.dataset.eventsUrl, location.href);
        if (failures) url.searchParams.set('reconnect', 'true');
        const next = new EventSource(url);
        stream = next;
        watchdog = setTimeout(reconnect, 30000);
        next.addEventListener('seats', event => {
            if (next !== stream) return;
            clearTimeout(fallback);
            clearTimeout(watchdog);
            watchdog = setTimeout(reconnect, 35000);
            failures = 0;
            generation++;
            announce('Đang cập nhật trực tiếp', true);
            try { reconcile(JSON.parse(event.data)); }
            catch { snapshot(); }
        });
        next.onerror = () => { if (next === stream) reconnect(); };
    }

    document.addEventListener('visibilitychange', () => {
        if (document.hidden) disconnect(); else connect();
    });
    window.addEventListener('pagehide', disconnect);
    window.addEventListener('pageshow', connect);
    connect();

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
            button.disabled = stopped || submitWhenSaved || selected.length === 0;
            button.textContent = submitWhenSaved ? 'Đang giữ ghế…' : 'Tiếp tục';
        });
    }

    function show(message) {
        error.textContent = message;
        error.hidden = !message;
    }

    async function send(seat, select) {
        const body = new URLSearchParams({seatId: seat.dataset.seatId, select: String(select), showtimeId: form.dataset.showtimeId});
        const csrf = form.querySelector('input[name="_csrf"]');
        if (csrf) body.append(csrf.name, csrf.value);
        let response;
        try {
            response = await fetch(form.dataset.holdUrl, {method: 'POST', body, headers: {Accept: 'application/json'}});
        } catch (failure) {
            throw new Error('Không thể kết nối tới máy chủ để giữ ghế.');
        }
        const result = await response.json().catch(() => ({}));
        if ([401, 403, 410].includes(response.status) || response.redirected) invalidSession();
        if (response.status === 409 && /^ghế/i.test(result.message || '')) seat.classList.add('occupied');
        if (!response.ok || typeof result.selected !== 'boolean') throw new Error(result.message || 'Không thể cập nhật ghế.');
        return result.selected;
    }

    // One request at a time, because the server handles a customer's seats in turn anyway.
    // Seats given back go first so they never count against the limit.
    async function save() {
        if (saving) return;
        generation++;
        saving = true;
        for (;;) {
            const changed = seats.filter(seat => wants(seat) !== saved.has(seat));
            const seat = changed.find(item => !wants(item)) || changed[0];
            if (!seat || stopped) break;
            seat.setAttribute('aria-busy', 'true');
            const select = wants(seat);
            try {
                if (await send(seat, select)) saved.add(seat); else saved.delete(seat);
                // The home and movie pages may have just learnt that there was no open order.
                try { sessionStorage.removeItem('cosmos.no-pending-payment'); } catch (e) { /* Private mode. */ }
            } catch (failure) {
                // Go back to what the server last confirmed, and let the customer look before moving on.
                seat.classList.toggle('selected', saved.has(seat));
                seat.disabled = stopped || seat.classList.contains('occupied');
                submitWhenSaved = false;
                refreshNeeded = true;
                show(failure.message);
            }
            seat.removeAttribute('aria-busy');
            seat.setAttribute('aria-pressed', String(wants(seat)));
            render();
        }
        saving = false;
        if (submitWhenSaved && !stopped) form.submit();
        else if (refreshNeeded) {
            refreshNeeded = false;
            snapshot();
        }
    }

    seats.forEach(seat => seat.addEventListener('click', () => {
        if (stopped || submitWhenSaved) return;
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
        if (stopped || !seats.some(wants)) { event.preventDefault(); return; }
        if (!saving) return;
        event.preventDefault();
        submitWhenSaved = true;
        render();
    });
    // The browser may bring the page back from its cache after "Back"; make the button usable again.
    window.addEventListener('pageshow', () => { submitWhenSaved = false; render(); });
    render();
})();

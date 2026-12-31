// The customer's unfinished order, on the profile page and as a small reminder on the home and movie pages:
// waiting for its payment, or only seats that are held so far.
(() => {
    const root = document.querySelector('[data-pending-payment]');
    if (!root) return;
    const profile = root.dataset.pendingPayment === 'profile';
    const all = name => document.querySelectorAll(`[data-pending-${name}]`);
    const message = root.querySelector('[data-pending-message]');
    const retry = root.querySelector('[data-pending-retry]');
    const body = root.querySelector('[data-pending-body]');
    // Browsing from page to page asks the server at most once a minute while there is nothing to pay.
    const NOTHING = 'cosmos.no-pending-payment', CLOSED = 'cosmos.closed-pending-payment', QUIET = 60000;
    const store = {
        get(key) { try { return sessionStorage.getItem(key); } catch (error) { return null; } },
        set(key, value) { try { sessionStorage.setItem(key, value); } catch (error) { /* Private mode: ask every time. */ } }
    };
    let timer = null;

    function text(name, value) { all(name).forEach(element => { element.textContent = value; }); }

    function say(value, failed = false) {
        if (!profile) { root.hidden = true; return; }
        message.textContent = value;
        message.hidden = !value;
        retry.hidden = !failed;
        body.hidden = Boolean(value);
    }

    function show(order) {
        const [year, month, day] = order.date.split('-');
        const reviewing = order.underReview, held = !order.paymentReference;
        text('title', order.movieTitle);
        text('when', `${order.time}, ${day}/${month}/${year} · ${order.roomName} · ${order.format}`);
        text('seats', order.seats.join(', '));
        text('combos', order.combos.map(item => `${item.quantity} × ${item.name}`).join(', '));
        all('combo-row').forEach(row => { row.hidden = !order.combos.length; });
        text('total', new Intl.NumberFormat('vi-VN').format(order.totalAmount) + ' ₫');
        text('status', reviewing ? 'Đã nhận một khoản chuyển, rạp đang kiểm tra. Vui lòng không chuyển thêm.'
            : held ? 'Đang giữ ghế, chưa thanh toán' : 'Chờ thanh toán');
        text('continue', held ? 'Tiếp tục đặt vé' : 'Tiếp tục thanh toán');
        all('reference').forEach(input => {
            input.name = held ? 'holdId' : 'paymentReference';
            input.value = held ? order.holdId : order.paymentReference;
            input.form.action = held ? input.form.dataset.heldAction : input.form.dataset.paymentAction;
            input.form.hidden = reviewing;
        });
        all('paid-warning').forEach(element => { element.hidden = held; });
        all('cancel').forEach(button => { button.hidden = reviewing; });
        all('review').forEach(link => { link.hidden = !reviewing; });
        all('poster').forEach(image => {
            image.onerror = () => {
                image.onerror = null;
                image.src = '/images/common/cosmos.png';
            };
            image.src = order.posterUrl || '/images/common/cosmos.png';
            image.alt = 'Poster ' + order.movieTitle;
        });
        // Counted from the time the server gave, so a wrong clock on this device does not matter.
        const end = performance.now() + order.remainingMillis;
        const tick = () => {
            const seconds = Math.max(0, Math.ceil((end - performance.now()) / 1000));
            text('time', `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`);
            if (seconds > 0) return;
            clearInterval(timer);
            say('Đơn đã hết thời gian giữ ghế, ghế và combo được hoàn lại.');
        };
        clearInterval(timer);
        say('');
        root.hidden = false;
        timer = setInterval(tick, 1000);
        tick();
    }

    async function load() {
        clearInterval(timer);
        if (!profile) root.hidden = true;
        if (!profile && Date.now() - Number(store.get(NOTHING) || 0) < QUIET) return;
        if (profile) say('Đang tải đơn chờ thanh toán…');
        try {
            const response = await fetch(root.dataset.url, {headers: {Accept: 'application/json'}});
            if (response.status === 204) {
                store.set(NOTHING, String(Date.now()));
                say('Bạn không có đơn nào đang chờ thanh toán.');
                return;
            }
            if (!response.ok) throw new Error('HTTP ' + response.status);
            const order = await response.json();
            store.set(NOTHING, '0');
            const id = order.paymentReference || order.holdId;
            if (!profile && store.get(CLOSED) === id) return;
            show(order);
            root.querySelector('[data-pending-close]')?.addEventListener('click', () => {
                store.set(CLOSED, id);
                clearInterval(timer);
                root.hidden = true;
            });
        } catch (error) {
            say('Chưa tải được đơn chờ thanh toán. Vui lòng thử lại.', true);
        }
    }

    retry?.addEventListener('click', load);
    window.addEventListener('pageshow', event => { if (event.persisted) load(); });
    load();
})();

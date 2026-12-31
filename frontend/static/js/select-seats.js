(() => {
    const form = document.getElementById('seatForm');
    if (!form) return;
    const seats = [...form.querySelectorAll('.seat-btn')];
    const confirmButtons = form.querySelectorAll('[data-seat-confirm]');
    const totals = form.querySelectorAll('[data-seat-total]');
    const list = document.getElementById('selectedSeatsList');
    const error = document.getElementById('seatError');
    const money = value => new Intl.NumberFormat('vi-VN').format(value) + ' ₫';
    let pending = false;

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
        confirmButtons.forEach(button => { button.disabled = pending || selected.length === 0 || selected.length > 5; });
    }

    seats.filter(seat => !seat.disabled).forEach(seat => seat.addEventListener('click', async () => {
        if (pending) return;
        pending = true;
        error.hidden = true;
        seat.disabled = true;
        seat.setAttribute('aria-busy', 'true');
        render();
        const body = new URLSearchParams({seatId: seat.dataset.seatId, select: String(!seat.classList.contains('selected'))});
        const csrf = form.querySelector('input[name="_csrf"]');
        if (csrf) body.append(csrf.name, csrf.value);
        try {
            const response = await fetch(form.dataset.holdUrl, {method: 'POST', body, headers: {Accept: 'application/json'}});
            const result = await response.json().catch(() => ({}));
            if (response.status === 409 && /ghế/i.test(result.message || '')) {
                seat.classList.remove('selected');
                seat.classList.add('occupied');
            }
            if (!response.ok) throw new Error(result.message || 'Không thể cập nhật ghế.');
            seat.classList.toggle('selected', result.selected);
        } catch (failure) {
            error.textContent = failure.message || 'Không thể kết nối tới máy chủ để giữ ghế.';
            error.hidden = false;
        } finally {
            pending = false;
            seat.disabled = seat.classList.contains('occupied');
            seat.removeAttribute('aria-busy');
            seat.setAttribute('aria-pressed', String(seat.classList.contains('selected')));
            render();
        }
    }));
    form.addEventListener('submit', event => { if (pending || confirmButtons[0].disabled) event.preventDefault(); });
    render();
})();

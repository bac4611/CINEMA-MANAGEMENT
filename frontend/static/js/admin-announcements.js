// Shows the email while the admin is writing it. The frame has no scripts and the server escapes all text.
(() => {
    const form = document.querySelector('[data-announcement-form]');
    const frame = document.querySelector('[data-announcement-preview]');
    if (!form || !frame) return;
    let timer, request;

    async function update() {
        request?.abort();
        const current = request = new AbortController();
        try {
            const response = await fetch(form.dataset.previewUrl, {
                method: 'POST', body: new URLSearchParams(new FormData(form)), signal: current.signal
            });
            if (response.ok) frame.srcdoc = await response.text();
            else if (response.status === 422) frame.srcdoc = '<body style="margin:40px;color:#b5a69b;font:22px/1.6 Arial">Nhập tiêu đề và nội dung để xem trước email.</body>';
        } catch (error) { /* Replaced by a newer one, or offline: keep the last preview. */ }
    }

    form.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(update, 400); });
    update();
})();

/* DAI-05: chi tiết báo cáo quản trị dùng dữ liệu máy chủ; đếm ký tự, xác nhận thao tác và chống gửi hai lần. */
(() => {
  const note = document.querySelector('#report-decision-note');
  const counter = document.querySelector('[data-decision-count]');
  const syncCount = () => {
    if (!note || !counter) return;
    const max = note.maxLength > 0 ? note.maxLength : 1500;
    counter.textContent = `${note.value.length}/${max}`;
  };
  if (note) {
    note.addEventListener('input', syncCount);
    syncCount();
  }

  document.querySelectorAll('[data-confirm-form]').forEach((form) => {
    let submitting = false;
    form.addEventListener('submit', (event) => {
      if (submitting) {
        event.preventDefault();
        return;
      }
      const message = form.getAttribute('data-confirm-form');
      if (message && !window.confirm(message)) {
        event.preventDefault();
        return;
      }
      submitting = true;
      form.querySelectorAll('button[type="submit"]').forEach((btn) => { btn.disabled = true; });
    });
  });

  const decisionForm = document.querySelector('[data-report-decision-form]');
  if (decisionForm) {
    let submitting = false;
    decisionForm.addEventListener('submit', (event) => {
      if (submitting) {
        event.preventDefault();
        return;
      }
      const submitter = event.submitter;
      const action = submitter ? submitter.value : '';
      const text = note ? note.value.trim() : '';
      if (text.length < 10) {
        event.preventDefault();
        if (note) note.focus();
        window.alert('Vui lòng nhập kết luận xử lý (tối thiểu 10 ký tự).');
        return;
      }
      const prompt = action === 'dismiss'
        ? 'Xác nhận bác bỏ báo cáo này? Quyết định không thể đảo ngược.'
        : 'Xác nhận đã xử lý báo cáo này? Hệ thống sẽ lưu vết kiểm toán và gửi thông báo.';
      if (!window.confirm(prompt)) {
        event.preventDefault();
        return;
      }
      submitting = true;
      if (action) {
        const hidden = document.createElement('input');
        hidden.type = 'hidden';
        hidden.name = 'action';
        hidden.value = action;
        decisionForm.appendChild(hidden);
      }
      decisionForm.querySelectorAll('button[type="submit"]').forEach((btn) => { btn.disabled = true; });
    });
  }
})();

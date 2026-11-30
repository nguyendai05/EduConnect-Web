/* DAI-05: kiểm tra tệp đính kèm, đếm ký tự và chống gửi hai lần cho biểu mẫu báo cáo vi phạm. */
(() => {
  const MAX_FILES = 5;
  const MAX_BYTES = 5 * 1024 * 1024;

  document.querySelectorAll('[data-report-create-form]').forEach((form) => {
    const desc = form.querySelector('[data-report-description]');
    const counter = form.querySelector('[data-report-desc-count]');
    const fileInput = form.querySelector('input[type="file"][name="files"]');
    const fileNote = form.querySelector('[data-report-files-note]');
    let submitting = false;

    const syncCount = () => {
      if (!desc || !counter) return;
      const max = desc.maxLength > 0 ? desc.maxLength : 2000;
      counter.textContent = `${desc.value.length}/${max}`;
    };

    if (desc) {
      desc.addEventListener('input', syncCount);
      syncCount();
    }

    if (fileInput) {
      fileInput.addEventListener('change', () => {
        const chosen = Array.from(fileInput.files || []);
        if (chosen.length > MAX_FILES) {
          window.alert(`Mỗi báo cáo chỉ đính kèm tối đa ${MAX_FILES} tệp minh chứng.`);
          fileInput.value = '';
          if (fileNote) fileNote.textContent = '';
          return;
        }
        const oversized = chosen.find((file) => file.size > MAX_BYTES);
        if (oversized) {
          window.alert(`Tệp "${oversized.name}" vượt quá giới hạn 5 MB.`);
          fileInput.value = '';
          if (fileNote) fileNote.textContent = '';
          return;
        }
        if (fileNote) {
          fileNote.textContent = chosen.length
            ? `Đã chọn ${chosen.length} tệp: ${chosen.map((f) => f.name).join(', ')}`
            : '';
        }
      });
    }

    form.addEventListener('submit', (event) => {
      if (submitting) {
        event.preventDefault();
        return;
      }
      if (desc && desc.value.trim().length < 10) {
        event.preventDefault();
        desc.focus();
        window.alert('Vui lòng mô tả sự việc ít nhất 10 ký tự.');
        return;
      }
      submitting = true;
      form.querySelectorAll('button[type="submit"]').forEach((btn) => { btn.disabled = true; });
    });
  });
})();

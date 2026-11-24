/* DAI-05: hàng đợi báo cáo quản trị dùng dữ liệu máy chủ; tự động lọc khi đổi danh mục lý do. */
(() => {
  document.querySelectorAll('[data-reports-filter-form] select').forEach((select) => {
    select.addEventListener('change', () => select.form.submit());
  });
})();

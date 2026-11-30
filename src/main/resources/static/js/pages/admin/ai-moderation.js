// BS01: Tương tác sàng lọc AI trên hàng đợi duyệt (chọn nhanh, lọc theo nhóm rủi ro) và điền gợi ý từ chối ở trang chi tiết.
(() => {
  const initAiModeration = () => {
    initQueueControls()
    initDetailControls()
  }

  function initQueueControls() {
    const toolbar = document.querySelector('[data-ai-toolbar]')
    if (!toolbar) return

    const checkboxes = () => Array.from(document.querySelectorAll('input[data-ai-bulk-item]'))
    const submitBtn = toolbar.querySelector('[data-ai-bulk-submit]')
    const toggleAllBtn = toolbar.querySelector('[data-ai-select-all]')
    const bulkForm = document.getElementById('ai-bulk-form')

    // Gắn nhãn nhóm AI lên từng dòng bảng/danh sách để lọc nhanh trên trang hiện tại.
    document.querySelectorAll('[data-ai-row-triage]').forEach(marker => {
      const hostRow = marker.closest('tr, article.pl-row')
      if (hostRow) {
        hostRow.dataset.aiTriage = marker.dataset.aiRowTriage
      }
    })

    const updateBulkCount = () => {
      const boxes = checkboxes().filter(cb => {
        const row = cb.closest('tr, article.pl-row')
        return !row || !row.classList.contains('is-ai-filtered-out')
      })
      const checkedCount = checkboxes().filter(cb => cb.checked).length
      if (submitBtn) {
        submitBtn.disabled = checkedCount === 0
        submitBtn.textContent = `Duyệt nhanh mục đã chọn (${checkedCount})`
      }
      if (toggleAllBtn && boxes.length > 0) {
        const allChecked = boxes.every(cb => cb.checked)
        toggleAllBtn.textContent = allChecked ? 'Bỏ chọn tất cả' : `Chọn tất cả 'Có thể duyệt' (${boxes.length})`
      }
    }

    document.addEventListener('change', event => {
      if (event.target.matches('input[data-ai-bulk-item]')) {
        updateBulkCount()
      }
    })

    if (toggleAllBtn) {
      toggleAllBtn.addEventListener('click', () => {
        const visibleBoxes = checkboxes().filter(cb => {
          const row = cb.closest('tr, article.pl-row')
          return !row || !row.classList.contains('is-ai-filtered-out')
        })
        if (!visibleBoxes.length) return
        const shouldCheck = !visibleBoxes.every(cb => cb.checked)
        visibleBoxes.forEach(cb => { cb.checked = shouldCheck })
        updateBulkCount()
      })
    }

    if (bulkForm) {
      bulkForm.addEventListener('submit', event => {
        const checkedCount = checkboxes().filter(cb => cb.checked).length
        if (checkedCount === 0) {
          event.preventDefault()
          return
        }
        const ok = window.confirm(
          `Xác nhận duyệt và công khai ${checkedCount} mục đã chọn thuộc nhóm 'Có thể duyệt'?\n` +
          `Hệ thống sẽ đối chiếu lại phiên bản nội dung và điều kiện nghiệp vụ trước khi công khai.`
        )
        if (!ok) event.preventDefault()
      })
    }

    const filterChips = Array.from(toolbar.querySelectorAll('[data-ai-filter]'))
    filterChips.forEach(chip => {
      chip.addEventListener('click', () => {
        const group = chip.dataset.aiFilter
        filterChips.forEach(c => c.classList.toggle('is-active', c === chip))
        document.querySelectorAll('[data-ai-triage]').forEach(row => {
          const match = group === 'ALL' || row.dataset.aiTriage === group
          row.classList.toggle('is-ai-filtered-out', !match)
        })
        updateBulkCount()
      })
    })

    updateBulkCount()
  }

  function initDetailControls() {
    const fillBtn = document.querySelector('[data-ai-fill-reason]')
    if (!fillBtn) return
    fillBtn.addEventListener('click', () => {
      const note = fillBtn.dataset.aiFillReason || ''
      const textarea = document.querySelector('textarea[name="reason"]')
      if (!textarea || !note) return
      textarea.value = note
      textarea.dispatchEvent(new Event('input', { bubbles: true }))
      textarea.focus()
    })
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', initAiModeration, { once: true })
  } else {
    initAiModeration()
  }
})()

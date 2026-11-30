/**
 * DAI-06 (BB10, BB11): Trang Tổng quan quản trị (/admin/dashboard).
 * Dữ liệu được truy vấn thực từ MySQL qua StatisticsService và gắn qua data-* JSON attributes.
 * Không gọi EduStore hay EduFixtures.
 */
(() => {
  const page = document.querySelector('[data-dashboard]')
  if (!page) return

  const parseJsonAttr = (node, attr, fallback) => {
    const raw = node ? node.getAttribute(attr) : null
    if (!raw) return fallback
    try {
      return JSON.parse(raw)
    } catch (_err) {
      return fallback
    }
  }

  const dailyEvents = parseJsonAttr(page, 'data-daily-events', [])
  const orderStatuses = parseJsonAttr(page, 'data-order-statuses', [])
  const sidebarCounts = parseJsonAttr(page, 'data-sidebar-counts', {})

  const chartHost = page.querySelector('[data-gmv-chart]')
  const summaryNode = page.querySelector('[data-gmv-summary]')
  const pieHost = page.querySelector('[data-order-status-pie]')
  const rangeForm = page.querySelector('[data-dashboard-range-form]')
  const fromInput = page.querySelector('[data-range-from]')
  const toInput = page.querySelector('[data-range-to]')
  const metricSelect = page.querySelector('[data-range-metric]')

  const renderRevenueBar = () => {
    if (!chartHost || !window.EduChart) return
    const metric = metricSelect ? metricSelect.value : 'platformFeeReleased'
    const from = fromInput ? fromInput.value : null
    const to = toInput ? toInput.value : null

    const series = window.EduChart.computeSeries(dailyEvents, { metric, from, to })
    window.EduChart.bar(chartHost, {
      title: `${series.metricLabel} theo ngày`,
      metricLabel: series.metricLabel,
      unit: series.unit,
      from: series.from,
      to: series.to,
      rows: series.rows,
      total: series.total,
      invalidReason: series.invalid ? series.invalidReason : null,
      emptyLabel: 'Không có sự kiện giải ngân trong khoảng ngày này.',
      description: `Biểu đồ cột ${series.metricLabel} theo ngày từ dữ liệu giải ngân thực tế.`
    })

    if (summaryNode) {
      if (series.invalid) {
        summaryNode.textContent = 'Khoảng ngày không hợp lệ: ngày bắt đầu phải trước hoặc bằng ngày kết thúc.'
      } else if (!series.rows.length) {
        summaryNode.textContent = 'Mô tả dữ liệu: không có đợt giải ngân trong khoảng ngày đã chọn.'
      } else {
        const detail = series.rows
          .map(row => `${row.label} ${window.EduChart.formatValue(row.value, series.unit)}`)
          .join('; ')
        summaryNode.textContent = `Mô tả dữ liệu: ${detail}.`
      }
    }
  }

  const renderOrderPie = () => {
    if (!pieHost || !window.EduChart) return
    window.EduChart.pie(pieHost, {
      title: null,
      slices: orderStatuses,
      emptyLabel: 'Chưa có đơn đăng ký trong cơ sở dữ liệu.',
      description: 'Biểu đồ tròn phân bố trạng thái đơn đăng ký toàn hệ thống.'
    })
  }

  const syncSidebarBadges = () => {
    const numberFmt = new Intl.NumberFormat('vi-VN')
    Object.keys(sidebarCounts || {}).forEach(rawPath => {
      const targetHref = window.EduRoute && typeof window.EduRoute.path === 'function'
        ? window.EduRoute.path(rawPath)
        : rawPath
      const badge = page.querySelector(`.admin-sidebar__item[href="${targetHref}"] .admin-sidebar__badge`)
        || page.querySelector(`.admin-sidebar__item[href="${rawPath}"] .admin-sidebar__badge`)
      if (!badge) return
      const val = Number(sidebarCounts[rawPath] || 0)
      badge.textContent = numberFmt.format(val)
      badge.setAttribute('aria-label', `${numberFmt.format(val)} mục chờ xử lý`)
    })
  }

  if (rangeForm) {
    rangeForm.addEventListener('submit', event => {
      event.preventDefault()
      renderRevenueBar()
    })
  }
  if (fromInput) fromInput.addEventListener('change', renderRevenueBar)
  if (toInput) toInput.addEventListener('change', renderRevenueBar)
  if (metricSelect) metricSelect.addEventListener('change', renderRevenueBar)

  renderRevenueBar()
  renderOrderPie()
  syncSidebarBadges()
})()

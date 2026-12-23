const TEMPLATE_LIST_PATH = '/admin/coupon/template/list'

/**
 * Keep coupon Mock behavior deliberately narrow: the read-only list can show an
 * honest empty state, while every coupon write still requires the real service.
 */
export function createCouponTransport({ useMock, request, ApiError }) {
  if (typeof request !== 'function' || typeof ApiError !== 'function') {
    throw new TypeError('createCouponTransport requires the shared request and ApiError')
  }

  return (path, options = {}) => {
    if (!useMock) return request(path, options)

    const method = String(options.method || 'GET').toUpperCase()
    if (path === TEMPLATE_LIST_PATH && method === 'GET') {
      const page = options.params?.page ?? 1
      const pageSize = options.params?.pageSize ?? 20
      return request(path, {
        ...options,
        mockFn: () => ({ page, pageSize, total: 0, records: [] }),
      })
    }

    throw new ApiError(3013, '券模板写入需要连接真实服务；演示模式不接受虚构写入')
  }
}

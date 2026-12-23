import { httpGet, httpPost, httpPut } from '@/api/client.js'
const id = value => encodeURIComponent(value)
const actions = { claim: 'claim', release: 'release', assign: 'assign', notes: 'notes', wait: 'wait', recheck: 'recheck', close: 'close' }
export const exceptionsApi = {
  list: params => httpGet('/exceptions', { params }),
  detail: no => httpGet(`/exceptions/${id(no)}`),
  action(no, action, body) {
    if (!Object.hasOwn(actions, action)) throw Error('不支持的处置动作')
    return httpPost(`/exceptions/${id(no)}/${actions[action]}`, body)
  },
  inbox: params => httpGet('/exception-inbox', { params }),
  read: no => httpPost(`/exception-inbox/${id(no)}/read`),
  retry: no => httpPost(`/exception-inbox/${id(no)}/retry`),
  unbound: params => httpGet('/exceptions/unbound-sources', { params }),
  policy: type => httpGet(`/exception-notification-policy/${id(type)}`),
  savePolicy: (type, shopId, body) => httpPut(`/exception-notification-policy/${id(type)}`, body),
}

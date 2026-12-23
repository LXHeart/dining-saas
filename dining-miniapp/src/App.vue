<script>
import { parseEntry, currentEntry, selectEntry, isDirectLaunch } from './common/shop-entry.mjs'
import { setToken } from './api/http.js'
import { useShopStore } from './store/shop.js'
export default {
  onLaunch() { selectEntry(''); setToken(''); this.firstShow = true },
  onShow(options) {
    useShopStore().showApp()
    if (isDirectLaunch(options) && (currentEntry() || parseEntry(options?.query || {}))) {
      this.firstShow = false
      selectEntry(''); setToken(''); useShopStore().switchShop('')
      uni.reLaunch({ url: '/pages/home/index' })
      return
    }
    if (this.firstShow) { this.firstShow = false; return }
    const token = parseEntry(options?.query || {})
    if (token && token !== currentEntry()) uni.reLaunch({ url: '/pages/home/index?entryToken=' + encodeURIComponent(token) })
  },
  onHide() { useShopStore().hideApp() }
}
</script>

<style>
/* ============ 全局设计变量（沿用交互原型的品牌色） ============ */
page {
  --brand: #D6430B;
  --brand-dark: #B23909;
  --brand-soft: #FFF5F0;
  --gold: #C8A063;
  --bg: #F7F4F1;
  --card: #FFFFFF;
  --line: #E3DCD5;
  --text: #423A35;
  --text2: #5C534C;
  --text3: #5C534C;
  --green: #0B7440;
  --red: #A8231B;
  --radius: 14rpx;

  background: var(--bg);
  color: var(--text);
  font-size: 28rpx;
  font-family: -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Microsoft YaHei', sans-serif;
}

/* ============ 通用类 ============ */
.card {
  background: var(--card);
  border-radius: var(--radius);
  margin: 20rpx 24rpx;
  padding: 28rpx;
}

.row {
  display: flex;
  align-items: center;
}

.between {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.muted {
  color: var(--text3);
  font-size: 24rpx;
}

.price {
  color: var(--brand);
  font-weight: 600;
}

.del {
  text-decoration: line-through;
  color: var(--text3);
  font-weight: 400;
}

.tag {
  display: inline-block;
  font-size: 20rpx;
  padding: 2rpx 10rpx;
  border-radius: 6rpx;
  background: var(--brand-soft);
  color: var(--brand-dark);
}

.tag-gold {
  background: #FBF3E4;
  color: #8A6A2F;
}

.tag-green {
  background: #E4F8EF;
  color: #00875A;
}

.btn {
  height: 88rpx;
  line-height: 88rpx;
  text-align: center;
  border-radius: 44rpx;
  background: var(--brand);
  color: #fff;
  font-size: 30rpx;
  font-weight: 600;
}

.btn-ghost {
  background: #fff;
  color: var(--text);
  border: 2rpx solid var(--line);
}

.btn-disabled {
  background: #D8D8DD;
}

.divider {
  height: 2rpx;
  background: var(--line);
  margin: 20rpx 0;
}
</style>

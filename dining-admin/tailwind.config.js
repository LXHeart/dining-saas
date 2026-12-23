/**
 * Tailwind 主题 —— 全部指向 src/styles/tokens.css 里的 CSS 变量。
 * 组件库本身只用 CSS 变量（见 src/components/ui/*.vue），
 * 这里是为了让「页面/布局」层也能用 Tailwind 工具类消费同一套令牌。
 *
 * ⚠️ 颜色用 `var(--xxx)` 而非 `rgb(var(--xxx) / <alpha-value>)`，
 * 因此 `bg-brand-500/20` 这类透明度修饰符不可用；
 * 需要半透明时请直接使用令牌（如 --mask / --brand-50 / --success-bg）。
 */

/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{vue,js}'],
  // 03-component-states.md §0.4 规则 A：所有 hover 只在真正支持 hover 的设备生成
  future: { hoverOnlyWhenSupported: true },
  theme: {
    // 断点：≤768 手机 / 769–1024 平板 / ≥1025 桌面
    screens: {
      sm: '640px',
      md: '769px', // 平板
      lg: '1025px', // 桌面
      xl: '1440px',
    },
    extend: {
      colors: {
        brand: {
          50: 'var(--brand-50)',
          100: 'var(--brand-100)',
          200: 'var(--brand-200)',
          300: 'var(--brand-300)',
          400: 'var(--brand-400)',
          500: 'var(--brand-500)',
          600: 'var(--brand-600)',
          700: 'var(--brand-700)',
          800: 'var(--brand-800)',
          900: 'var(--brand-900)',
        },
        n: {
          0: 'var(--n-0)',
          50: 'var(--n-50)',
          100: 'var(--n-100)',
          200: 'var(--n-200)',
          300: 'var(--n-300)',
          400: 'var(--n-400)',
          500: 'var(--n-500)',
          600: 'var(--n-600)',
          700: 'var(--n-700)',
          800: 'var(--n-800)',
          900: 'var(--n-900)',
          950: 'var(--n-950)',
        },
        success: {
          DEFAULT: 'var(--success)',
          text: 'var(--success-text)',
          bg: 'var(--success-bg)',
          border: 'var(--success-border)',
        },
        warning: {
          DEFAULT: 'var(--warning)',
          text: 'var(--warning-text)',
          bg: 'var(--warning-bg)',
          border: 'var(--warning-border)',
        },
        danger: {
          DEFAULT: 'var(--danger)',
          text: 'var(--danger-text)',
          bg: 'var(--danger-bg)',
          border: 'var(--danger-border)',
        },
        purple: {
          DEFAULT: 'var(--purple)',
          text: 'var(--purple-text)',
          bg: 'var(--purple-bg)',
          border: 'var(--purple-border)',
        },
        surface: {
          page: 'var(--page-bg)',
          card: 'var(--card-bg)',
          border: 'var(--border)',
          'border-strong': 'var(--border-strong)',
          divider: 'var(--divider)',
        },
        /* ---- 03-component-states.md §0.2 约定的命名（页面层按这套写 class） ---- */
        warm: {
          0: 'var(--n-0)',
          50: 'var(--n-50)',
          100: 'var(--n-100)',
          200: 'var(--n-200)',
          300: 'var(--n-300)',
          400: 'var(--n-400)',
          500: 'var(--n-500)',
          600: 'var(--n-600)',
          700: 'var(--n-700)',
          800: 'var(--n-800)',
          900: 'var(--n-900)',
          950: 'var(--n-950)',
        },
        ok: {
          bg: 'var(--success-bg)',
          bd: 'var(--success-border)',
          fl: 'var(--success)',
          tx: 'var(--success-text)',
        },
        warn: {
          bg: 'var(--warning-bg)',
          bd: 'var(--warning-border)',
          fl: 'var(--warning)',
          tx: 'var(--warning-text)',
        },
        bad: {
          bg: 'var(--danger-bg)',
          bd: 'var(--danger-border)',
          fl: 'var(--danger)',
          tx: 'var(--danger-text)',
        },
        pur: {
          bg: 'var(--purple-bg)',
          bd: 'var(--purple-border)',
          fl: 'var(--purple)',
          tx: 'var(--purple-text)',
        },
        div: 'var(--divider)',
        /* 状态 token：禁用 / 焦点（03 §0.3） */
        ui: {
          'disabled-bg': 'var(--ui-disabled-bg)',
          'disabled-surface': 'var(--ui-disabled-surface)',
          'disabled-border': 'var(--ui-disabled-border)',
          'disabled-text': 'var(--ui-disabled-text)',
          'focus-ring': 'var(--ui-focus-ring)',
          'focus-gap': 'var(--ui-focus-gap)',
          active: 'var(--ui-active-bg)',
        },
      },
      fontFamily: {
        sans: 'var(--font-sans)',
        num: 'var(--font-num)',
        mono: 'var(--font-mono)',
      },
      fontSize: {
        'display-xl': ['var(--fs-display-xl)', { lineHeight: '1.1', fontWeight: '700', letterSpacing: '-0.02em' }],
        'display-lg': ['var(--fs-display-lg)', { lineHeight: '1.15', fontWeight: '700', letterSpacing: '-0.015em' }],
        'display-md': ['var(--fs-display-md)', { lineHeight: '1.2', fontWeight: '700', letterSpacing: '-0.01em' }],
        'display-sm': ['var(--fs-display-sm)', { lineHeight: '1.25', fontWeight: '700' }],
        'title-page': ['var(--fs-title-page)', { lineHeight: '1.4', fontWeight: '600' }],
        'title-section': ['var(--fs-title-section)', { lineHeight: '1.5', fontWeight: '600' }],
        'title-card': ['var(--fs-title-card)', { lineHeight: '1.5', fontWeight: '600' }],
        body: ['var(--fs-body)', { lineHeight: '1.6' }],
        'body-sm': ['var(--fs-body-sm)', { lineHeight: '1.5' }],
        caption: ['var(--fs-caption)', { lineHeight: '1.5' }],
        label: ['var(--fs-label)', { lineHeight: '1.4', fontWeight: '500', letterSpacing: '0.02em' }],
        micro: ['var(--fs-micro)', { lineHeight: '1.3', fontWeight: '500', letterSpacing: '0.03em' }],
      },
      borderRadius: {
        xs: 'var(--r-xs)',
        sm: 'var(--r-sm)',
        md: 'var(--r-md)',
        lg: 'var(--r-lg)',
        xl: 'var(--r-xl)',
        pill: 'var(--r-pill)',
      },
      boxShadow: {
        xs: 'var(--sh-xs)',
        sm: 'var(--sh-sm)',
        md: 'var(--sh-md)',
        lg: 'var(--sh-lg)',
        brand: 'var(--sh-brand)',
        // ring: 'var(--ring)' 已删除 —— --ring 指向 #FFE8DC（白底 1.18:1），
        // 远低于 SC 1.4.11 的 3:1，且在 src/ 中零使用。焦点样式走
        // --ui-focus-ring / --ui-focus-gap / --ui-focus-w（见 base.css 焦点环段）。
        focus: '0 0 0 var(--ui-focus-w) var(--ui-focus-ring)',
      },
      spacing: {
        tap: 'var(--tap-min)', // 44px 最小触控
        topbar: 'var(--h-topbar)',
        tabbar: 'var(--h-tabbar)',
        sidebar: 'var(--sidebar-w)',
        page: 'var(--page-pad)',
        card: 'var(--card-pad)',
        'gap-card': 'var(--gap-card)',
        'gap-section': 'var(--gap-section)',
      },
      height: {
        control: 'var(--h-control)',
        'btn-sm': 'var(--h-btn-sm)',
        'btn-md': 'var(--h-btn-md)',
        'btn-lg': 'var(--h-btn-lg)',
      },
      minHeight: {
        tap: 'var(--tap-min)',
        control: 'var(--h-control)',
      },
      minWidth: {
        tap: 'var(--tap-min)',
      },
      transitionTimingFunction: {
        std: 'var(--ease)',
      },
      transitionDuration: {
        micro: 'var(--dur-micro)',
        base: 'var(--dur-base)',
        panel: 'var(--dur-panel)',
      },
      zIndex: {
        tabbar: '50',
        overlay: '60',
        toast: '80',
      },
    },
  },
  plugins: [],
}

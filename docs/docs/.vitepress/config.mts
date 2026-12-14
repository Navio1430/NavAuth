import { withBase, defineConfig } from 'vitepress';
import { withSidebar } from 'vitepress-sidebar';
import { withMermaid } from 'vitepress-plugin-mermaid';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

// the NavAuth version from the root build.gradle.kts (`version = "..."` in allprojects)
const navAuthVersion = (() => {
  const gradle = readFileSync(fileURLToPath(new URL('../../../build.gradle.kts', import.meta.url)), 'utf8');
  const match = gradle.match(/^\s*version\s*=\s*"([^"]+)"/m);
  if (!match) throw new Error('NavAuth version not found in build.gradle.kts');
  return match[1];
})();

let basePath = '/NavAuth/docs';

// https://vitepress.dev/reference/site-config
const vitePressOptions = {
  base: basePath,
  outDir: '../dist/docs',
  ignoreDeadLinks: [
    /\/javadoc\//
  ],
  head: [['link', { rel: 'icon', href: basePath + '/navauth-logo.svg' }]],
  markdown: {
    // %NAVAUTH_VERSION% anywhere in a page, code blocks included, becomes the current version
    config: (md) => {
      md.core.ruler.before('normalize', 'navauth-version', (state) => {
        state.src = state.src.replaceAll('%NAVAUTH_VERSION%', navAuthVersion);
      });
    },
  },
  mermaid: {
    // SVG text labels: HTML labels are measured before the site font loads and get cut off
    htmlLabels: false,
  },
  vite: {
    optimizeDeps: {
      // pnpm keeps mermaid's own dependencies (CommonJS ones such as dayjs) out of the top
      // node_modules: pre-bundle mermaid as a whole, or the browser fails to import them
      include: ['mermaid'],
    },
  },
  title: "NavAuth Docs",
  description: "Official NavAuth auth & auto-login plugin docs.",
  themeConfig: {
    logo: '/navauth-logo.svg',
    // https://vitepress.dev/reference/default-theme-config
    nav: [
      { text: 'Home', link: '/' },
      { text: 'Docs', link: '/navauth-release' }
    ],

    footer: {
      message: `Made by Navio1430 and Contributors with ❤️`,
      copyright: `Copyright © ${new Date().getFullYear()} Sapphire Code sp. z o.o. & Oliwier Fijas
        <br>Powered by Sapphire Code <img src='${basePath}/sapphire-logo.svg' width='16' alt='Sapphire Code' style='vertical-align: middle; display: inline;'>
        <br><br>Docs generated with VitePress`,
    },

    socialLinks: [
      { icon: 'github', link: 'https://github.com/Navio1430' },
      { icon: 'discord', link: 'https://discord.gg/kREwg5Drnn' }
    ]
  }
};

const vitePressSidebarOptions = {
  documentRootPath: '/docs',
  hyphenToSpace: true,
  capitalizeFirst: true,
  useTitleFromFileHeading: true,
  excludeByGlobPattern: 'generated/**'
};

// withMermaid renders ```mermaid code blocks as diagrams
export default withMermaid(defineConfig(withSidebar(vitePressOptions, vitePressSidebarOptions)));
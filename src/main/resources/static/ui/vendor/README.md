# Task editor browser assets

- Cherry Markdown 0.11.15, from `npm pack cherry-markdown@0.11.15`. Copy only the core UMD, minified stylesheet, Mermaid add-on UMD, and icon fonts from its published `dist`. The Apache-2.0 license and notices come from release source commit `8fcc548bf7d5bc2a82b874df510e8bb1589a9e51`.
- Mermaid 12.4.1, from `npm pack mermaid@12.4.1`. Copy `dist/mermaid.min.js` and `LICENSE` from the published archive.

- KaTeX 0.19.1, from `npm pack katex@0.19.1`. Copy the minified JS and stylesheet, WOFF2 fonts, and `LICENSE` from the published archive.

The task form loads these files on opening the composer. Maven serves and packages them as static assets. There is no CDN dependency.

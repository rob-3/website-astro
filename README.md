# [robertboyd.dev](https://robertboyd.dev)

My personal website and blog. Built with a small Clojure/Babashka static
site generator.

## Building

Requires `babashka`, `pandoc`, and `libwebp` (`cwebp` and `webpinfo`).

```sh
bb build.clj
```

Output is written to `dist/`. To preview locally:

```sh
python3 -m http.server 4321 -d dist
```

With Nix:

```sh
nix develop -c bb build.clj
# or
nix build .#
```

## Content

- Blog posts live in `content/blog/` as Markdown with YAML frontmatter.
- Source images live in `assets/`; the build optimizes them to WebP in
  `dist/assets/` and rewrites `<img>` tags in posts.
- Static files live in `public/` and are copied to `dist/`.

## License

Image assets are copyrighted by their respective owners and may not be reused elsewhere without permission.

Aside from any image assets, this project is licensed under the Mozilla Public License 2.0. See `LICENSE` for details.

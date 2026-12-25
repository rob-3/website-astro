#!/usr/bin/env bb

(ns build
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str])
  (:import (java.time LocalDateTime ZoneOffset)
           (java.time.format DateTimeFormatter)
           (java.util Locale)))

(def root
  (str (fs/parent (fs/absolutize (or (System/getProperty "babashka.file") "build.clj")))))

(defn pth [& parts]
  (str (apply fs/path root parts)))

(def dist (pth "dist"))
(def site-url "https://robertboyd.dev")
(def site-title "robertboyd.dev")
(def site-description
  "Welcome to the personal website of Robert Boyd. I'm a software engineer interested in compilers and the web!")
(def github-url "https://github.com/rob-3")
(def linkedin-url "https://linkedin.com/in/robertboyd3")

(defn esc [x]
  (-> (str x)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(defn run-cmd [cmd & [opts]]
  (let [res @(p/process cmd (merge {:out :string :err :string} opts))]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "Command failed: " (str/join " " cmd) "\n" (:err res)) res)))
    res))

(defn ensure-tool [tool]
  (when-not (fs/which tool)
    (throw (ex-info (str "Required tool not found on PATH: " tool) {:tool tool}))))

(defn copy-dir! [src dst]
  (fs/create-dirs dst)
  (doseq [f (fs/list-dir src)]
    (let [target (fs/path dst (fs/file-name f))]
      (if (fs/directory? f)
        (copy-dir! f target)
        (fs/copy f target)))))

(defn write-file! [path content]
  (fs/create-dirs (fs/parent path))
  (spit path content))

(defn slurp-icon [name]
  (slurp (pth "templates" "icons" (str name ".svg"))))

(def github-icon (slurp-icon "github"))
(def linkedin-icon (slurp-icon "linkedin"))
(def arrow-icon (slurp-icon "arrow-right"))
(def repo-icon (slurp-icon "repo"))
(def star-icon (slurp-icon "star"))
(def fork-icon (slurp-icon "fork"))

;; ---------------------------------------------------------------------------
;; Image optimization
;; ---------------------------------------------------------------------------

(defn webp-dimensions [file]
  (let [out (:out (run-cmd ["webpinfo" file]))
        w (some-> (re-find #"Width:\s*(\d+)" out) second parse-long)
        h (some-> (re-find #"Height:\s*(\d+)" out) second parse-long)]
    (when-not (and w h)
      (throw (ex-info (str "Could not read WebP dimensions for " file) {:output out})))
    {:width w :height h}))

(defn cwebp! [src out resize]
  (let [args (cond-> ["cwebp" "-quiet" "-q" "75" "-m" "6" "-metadata" "none"]
               resize (into ["-resize" (str (first resize)) (str (second resize))]))]
    (run-cmd (into args [src "-o" out]))))

(defn optimize-image [filename]
  (let [src (pth "assets" filename)
        base (str/replace filename #"(?i)\.(png|jpe?g|webp)$" "")
        out (pth dist "assets" (str base ".webp"))
        max-dim (if (= base "robert-boyd") 320 1600)]
    (fs/create-dirs (fs/parent out))
    (if (re-find #"(?i)\.webp$" filename)
      (fs/copy src out)
      (let [tmp (str out ".tmp")]
        (cwebp! src tmp nil)
        (let [{:keys [width height]} (webp-dimensions tmp)]
          (if (> (max width height) max-dim)
            (let [resize (if (>= width height)
                           [max-dim 0]
                           [0 max-dim])]
              (cwebp! src out resize)
              (fs/delete-if-exists tmp))
            (fs/move tmp out)))))
    (let [{:keys [width height]} (webp-dimensions out)]
      {:filename filename
       :url (str "/assets/" base ".webp")
       :width width
       :height height
       :bytes (fs/size src)
       :out-bytes (fs/size out)})))

(defn optimize-all-images []
  (ensure-tool "cwebp")
  (ensure-tool "webpinfo")
  (let [files (->> (fs/list-dir (pth "assets"))
                   (filter fs/regular-file?)
                   (map #(str (fs/file-name %)))
                   (filter #(re-find #"(?i)\.(png|jpe?g|webp)$" %))
                   sort)
        entries (mapv optimize-image files)
        before (reduce + (map :bytes entries))
        after (reduce + (map :out-bytes entries))]
    (println (format "Optimized %d images: %.2f MiB -> %.2f MiB"
                     (count entries)
                     (/ before 1048576.0)
                     (/ after 1048576.0)))
    (into {} (map (juxt :filename identity) entries))))

;; ---------------------------------------------------------------------------
;; Content rendering
;; ---------------------------------------------------------------------------

(defn parse-frontmatter [text]
  (let [[_ fm body] (re-matches #"(?s)---\n(.*?)\n---\n?(.*)" text)]
    (when-not fm
      (throw (ex-info "Missing frontmatter" {:text (subs text 0 (min 80 (count text)))})))
    (let [pairs (keep (fn [line]
                        (when-let [[_ k v] (re-matches #"^([A-Za-z0-9_-]+):\s*(.*)$" line)]
                          [(keyword k) (str/replace v #"^\"|\"$" "")]))
                      (str/split-lines fm))]
      {:meta (into {} pairs) :body body})))

(def formatters
  [(DateTimeFormatter/ofPattern "MMM d yyyy HH:mm" Locale/ENGLISH)
   (DateTimeFormatter/ofPattern "EEE MMM d yyyy HH:mm" Locale/ENGLISH)
   (DateTimeFormatter/ofPattern "MMMM d yyyy HH:mm" Locale/ENGLISH)])

(defn parse-date [s]
  (let [ldt (some (fn [fmt]
                    (try
                      (LocalDateTime/parse s fmt)
                      (catch Exception _ nil)))
                  formatters)]
    (when-not ldt
      (throw (ex-info (str "Could not parse date: " s) {:date s})))
    (.atOffset ldt ZoneOffset/UTC)))

(defn fmt-date [dt pattern locale]
  (.format dt (DateTimeFormatter/ofPattern pattern locale)))

(defn iso-date [dt] (fmt-date dt "uuuu-MM-dd'T'HH:mm:ss.SSS'Z'" Locale/US))
(defn rss-date [dt] (fmt-date dt "EEE, dd MMM yyyy HH:mm:ss 'GMT'" Locale/ENGLISH))
(defn post-date [dt] (fmt-date dt "M/d/yy, h:mm a" Locale/US))
(defn index-date [dt] (fmt-date dt "MMM d, uuuu" Locale/US))

(defn pandoc [markdown]
  (:out (run-cmd ["pandoc" "-f" "markdown" "-t" "html" "--wrap=none"]
                 {:in markdown})))

(defn optimize-img-tags [html images]
  (str/replace html #"(?is)<img\b[^>]*>"
               (fn [tag]
                 (if-let [[_ src] (re-find #"(?i)src=\"/assets/([^\"]+)\"" tag)]
                   (if-let [entry (get images src)]
                     (let [tag (str/replace tag #"(?i)\s+quality=\"[^\"]*\"" "")
                           tag (str/replace tag (str "src=\"/assets/" src "\"")
                                            (str "src=\"" (:url entry) "\""))]
                       (str/replace tag #"/?>$"
                                    (str " width=\"" (:width entry)
                                         "\" height=\"" (:height entry)
                                         "\" loading=\"lazy\" decoding=\"async\">")))
                     tag)
                   tag))))

(defn read-posts [images]
  (->> (fs/list-dir (pth "content" "blog"))
       (filter fs/regular-file?)
       (map #(str (fs/file-name %)))
       (filter #(str/ends-with? % ".md"))
       (map (fn [filename]
              (let [{:keys [meta body]} (parse-frontmatter (slurp (pth "content" "blog" filename)))
                    slug (str/replace filename #"\.md$" "")
                    html (-> (pandoc body)
                             (optimize-img-tags images))
                    date (parse-date (:pubDate meta))]
                {:slug slug
                 :path (str "/blog/" slug "/")
                 :title (:title meta)
                 :description (:description meta)
                 :date date
                 :html html})))
       (sort-by :date)))

;; ---------------------------------------------------------------------------
;; HTML templates
;; ---------------------------------------------------------------------------

(def footer
  (str
   "<footer class=\"site-footer\">"
   "<a class=\"social-link\" href=\"" (esc github-url) "\">"
   "<div class=\"social-inner\">" github-icon "<span>GitHub</span></div></a>"
   "<a class=\"social-link\" href=\"" (esc linkedin-url) "\">"
   "<div class=\"social-inner\">" linkedin-icon "<span>LinkedIn</span></div></a>"
   "</footer>"))

(defn render-layout [{:keys [title body head]}]
  (str "<!DOCTYPE html>\n"
       "<html lang=\"en\">\n"
       "<head>\n"
       "<meta charset=\"utf-8\">\n"
       "<meta name=\"viewport\" content=\"width=device-width\">\n"
       "<title>" (esc title) "</title>\n"
       "<link rel=\"stylesheet\" href=\"/styles.css\">\n"
       (or head "") "\n"
       "</head>\n"
       "<body>\n"
       "<div class=\"site\">\n"
       body "\n"
       footer "\n"
       "</div>\n"
       "</body>\n"
       "</html>\n"))

(def language-colors
  {"TypeScript" "#3178c6"
   "JavaScript" "#f1e05a"
   "TeX" "#3D6117"
   "C#" "#178600"})

(def repos
  [{:name "steel-lang"
    :url "https://github.com/rob-3/steel-lang"
    :description "A JavaScript-like language with true pass-by-reference semantics"
    :language "TypeScript"
    :stars 1
    :forks 0}
   {:name "daydream"
    :url "https://github.com/poop-team/daydream"
    :description "Social platform for sharing and creating AI images generated by Stable Diffusion"
    :language "TypeScript"
    :stars 8
    :forks 5}
   {:name "morgan-and-morgan-2023"
    :url "https://github.com/rob-3/morgan-and-morgan-2023"
    :description "CaseLink: a tool for rapid triage of legal calls and communication"
    :language "JavaScript"
    :stars 0
    :forks 3}
   {:name "codereview"
    :url "https://github.com/rob-3/codereview"
    :description "A tool for sharing uncommitted working trees rapidly"
    :language "JavaScript"
    :stars 0
    :forks 0}
   {:name "resume"
    :url "/resume.pdf"
    :description "My resume, built with LaTeX"
    :language "TeX"
    :stars 0
    :forks 0}
   {:name "twilight-forest"
    :url "https://dev.azure.com/rob-3/_git/twilight-forest"
    :description "A VR game built with Unity for the Quest 2. Unrelated to the Minecraft mod."
    :language "C#"
    :stars 0
    :forks 0}])

(defn repo-card [repo]
  (let [color (get language-colors (:language repo) "")]
    (str
     "<div class=\"card\">"
     "<a class=\"repo-link\" href=\"" (esc (:url repo)) "\">"
     "<div class=\"repo-card\">"
     "<div class=\"repo-title\">" repo-icon
     "<span class=\"repo-name\">" (esc (:name repo)) "</span></div>"
     "<div class=\"repo-description\">"
     (esc (or (:description repo) "No description, website, or topics provided."))
     "</div>"
     "<div class=\"repo-meta\">"
     (when (:language repo)
       (str "<span class=\"repo-meta-item\">"
            "<span class=\"lang-dot\" style=\"background-color: " color ";\"></span>"
            "<span>" (esc (:language repo)) "</span></span>"))
     (when (pos? (:stars repo))
       (str "<span class=\"repo-meta-item\">" star-icon
            "<span>" (:stars repo) "</span></span>"))
     (when (pos? (:forks repo))
       (str "<span class=\"repo-meta-item\">" fork-icon
            "<span>" (:forks repo) "</span></span>"))
     "</div>"
     "</div></a></div>")))

(defn home-page [images]
  (let [avatar (get images "robert-boyd.png")
        body
        (str
         "<header class=\"home-header\">"
         "<img class=\"avatar\" src=\"" (esc (:url avatar))
         "\" alt=\"Robert Boyd\" width=\"" (:width avatar)
         "\" height=\"" (:height avatar)
         "\" loading=\"lazy\" decoding=\"async\">"
         "<h1 class=\"home-title\">Robert Boyd</h1>"
         "</header>"
         "<main class=\"home-main\">"
         "<p class=\"home-description\">A curious student and software developer at the University of Central Florida passionate about programming languages and the web</p>"
         "<a class=\"button\" href=\"/blog\">Read my blog!" arrow-icon "</a>"
         "<div class=\"projects-wrap\">"
         "<section class=\"projects-section\">"
         "<h2 class=\"projects-heading\"><a href=\"" (esc github-url) "\">My Projects</a></h2>"
         "<div class=\"projects-inner\"><div class=\"cards\">"
         (apply str (map repo-card repos))
         "</div></div>"
         "</section>"
         "</div>"
         "</main>")]
    (render-layout {:title "Robert Boyd" :body body})))

(defn blog-index-page [posts]
  (let [body
        (str
         "<div class=\"center-wrap\"><main class=\"panel\">"
         "<h1>Posts</h1>"
         "<ul class=\"post-list\">"
         (apply str
                (for [post posts]
                  (str "<li class=\"post-item\">"
                       "<a href=\"" (esc (:path post)) "\">" (esc (:title post)) "</a>"
                       "<time datetime=\"" (iso-date (:date post)) "\">"
                       (index-date (:date post)) "</time>"
                       "</li>")))
         "</ul></main></div>")]
    (render-layout {:title "Posts" :body body})))

(defn blog-post-page [post]
  (let [body
        (str
         "<div class=\"center-wrap\"><main class=\"panel\">"
         "<article>"
         "<h1 class=\"post-title\">" (esc (:title post)) "</h1>"
         "<div><time class=\"dateline\" datetime=\"" (iso-date (:date post)) "\">"
         (post-date (:date post)) "</time></div>"
         "<div class=\"post-content\">" (:html post) "</div>"
         "</article>"
         "<div class=\"post-footer\">"
         "<form class=\"post-nav\" action=\"https://email-worker.rob-3.workers.dev/subscribe-form\" method=\"post\" name=\"email\">"
         "<div class=\"nav-left\"><a href=\"/blog\">← All Posts</a></div>"
         "<div class=\"nav-right\"><a href=\"mailto:blog@robertboyd.dev\">Email me!</a></div>"
         "</form>"
         "</div>"
         "</main></div>")]
    (render-layout {:title (:title post) :body body})))

(defn check-email-page []
  (let [body
        (str
         "<div class=\"center-wrap\"><main class=\"panel text-center\">"
         "Please check your email to confirm your subscription."
         "</main></div>")]
    (render-layout {:title "Email submitted!" :body body})))

(def verify-email-script
  (str
   "<script defer>\n"
   "document.addEventListener(\"DOMContentLoaded\", () => {\n"
   "  const output = document.getElementById(\"output\");\n"
   "  const params = new URLSearchParams(window.location.search);\n"
   "  const uuid = params.get(\"uuid\");\n"
   "  if (uuid) {\n"
   "    (async () => {\n"
   "      const { result } = await fetch(\n"
   "        `https://email-worker.rob-3.workers.dev/verify-email?uuid=${uuid}`,\n"
   "        { method: \"POST\" },\n"
   "      ).then((res) => res.json());\n"
   "      output.innerHTML = result;\n"
   "    })();\n"
   "  }\n"
   "});\n"
   "</script>"))

(defn verify-email-page []
  (let [body
        (str
         "<div class=\"center-wrap\"><main class=\"panel text-center\">"
         "<div id=\"output\">Loading...</div>"
         "</main></div>")]
    (render-layout {:title "Verify your email"
                    :body body
                    :head verify-email-script})))

;; ---------------------------------------------------------------------------
;; Feeds / metadata
;; ---------------------------------------------------------------------------

(defn rss-xml [posts]
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
       "<rss version=\"2.0\" xmlns:content=\"http://purl.org/rss/1.0/modules/content/\">"
       "<channel>"
       "<title>" (esc site-title) "</title>"
       "<description>" (esc site-description) "</description>"
       "<link>" site-url "/</link>"
       (apply str
              (for [post posts]
                (str "<item>"
                     "<title>" (esc (:title post)) "</title>"
                     "<link>" site-url (:path post) "</link>"
                     "<guid isPermaLink=\"true\">" site-url (:path post) "</guid>"
                     "<description>" (esc (:description post)) "</description>"
                     "<pubDate>" (rss-date (:date post)) "</pubDate>"
                     "<content:encoded>" (esc (:html post)) "</content:encoded>"
                     "</item>")))
       "</channel></rss>"))

(defn sitemap-urls [posts]
  (concat ["/" "/blog/"]
          (map :path (sort-by :slug posts))
          ["/check-email/" "/verify-email/"]))

(defn sitemap-0-xml [posts]
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
       "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">"
       (apply str
              (for [u (sitemap-urls posts)]
                (str "<url><loc>" (esc (str site-url u)) "</loc></url>")))
       "</urlset>"))

(def sitemap-index-xml
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
       "<sitemapindex xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">"
       "<sitemap><loc>" site-url "/sitemap-0.xml</loc></sitemap>"
       "</sitemapindex>"))

;; ---------------------------------------------------------------------------
;; Build
;; ---------------------------------------------------------------------------

(defn build []
  (ensure-tool "pandoc")
  (fs/delete-tree dist)
  (fs/create-dirs dist)
  (copy-dir! (pth "public") dist)
  (let [images (optimize-all-images)
        posts (read-posts images)]
    (write-file! (pth dist "styles.css") (slurp (pth "styles" "site.css")))
    (write-file! (pth dist "index.html") (home-page images))
    (write-file! (pth dist "blog" "index.html") (blog-index-page posts))
    (doseq [post posts]
      (write-file! (pth dist "blog" (:slug post) "index.html") (blog-post-page post)))
    (write-file! (pth dist "check-email" "index.html") (check-email-page))
    (write-file! (pth dist "verify-email" "index.html") (verify-email-page))
    (write-file! (pth dist "404.html") "<!DOCTYPE html><p>404 Not Found</p>")
    (write-file! (pth dist "rss.xml") (rss-xml (sort-by :slug posts)))
    (write-file! (pth dist "sitemap-index.xml") sitemap-index-xml)
    (write-file! (pth dist "sitemap-0.xml") (sitemap-0-xml posts))
    (println (str "Built " (+ 5 (count posts)) " pages to " dist))))

(build)

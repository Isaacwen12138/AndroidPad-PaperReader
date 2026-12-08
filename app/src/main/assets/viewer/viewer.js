(function () {
  const md = typeof window.markdownit === "function"
    ? window.markdownit({
        html: true,
        linkify: true,
        typographer: false,
        breaks: true
      })
    : null;

  function renderLatexToHtml(expr, displayMode) {
    if (window.katex && typeof window.katex.renderToString === "function") {
      try {
        return window.katex.renderToString(expr.trim(), {
          displayMode: displayMode,
          throwOnError: false,
          strict: false,
          trust: true
        });
      } catch (e) {
        console.warn("KaTeX renderToString warning:", e);
      }
    }
    return displayMode ? "$$" + expr + "$$" : "$" + expr + "$";
  }

  function renderMarkdownHtml(text) {
    if (!text) return "";
    if (md) {
      // Protect and directly render all LaTeX delimiters via KaTeX
      const placeholders = [];
      function protectMath(regex, src, displayMode) {
        return src.replace(regex, function (_, inner) {
          const idx = placeholders.length;
          placeholders.push(renderLatexToHtml(inner, displayMode));
          return "MATHPLACEHOLDER" + idx + "ENDMATH";
        });
      }
      let protectedText = protectMath(/\$\$([\s\S]+?)\$\$/g, text, true);
      protectedText = protectMath(/\\\[([\s\S]+?)\\\]/g, protectedText, true);
      protectedText = protectMath(/\\\(([\s\S]+?)\\\)/g, protectedText, false);
      protectedText = protectMath(/\$([^\n$]+?)\$/g, protectedText, false);

      let html = md.render(protectedText);
      html = html.replace(/MATHPLACEHOLDER(\d+)ENDMATH/g, function (_, i) {
        return placeholders[Number(i)] || "";
      });
      return html;
    }
    return text
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/\n/g, "<br/>");
  }

  function applyKatex(element) {
    if (typeof window.renderMathInElement === "function") {
      try {
        window.renderMathInElement(element, {
          delimiters: [
            { left: "$$", right: "$$", display: true },
            { left: "$", right: "$", display: false },
            { left: "\\[", right: "\\]", display: true },
            { left: "\\(", right: "\\)", display: false }
          ],
          throwOnError: false,
          strict: false
        });
      } catch (e) {
        console.warn("KaTeX render warning:", e);
      }
    }
  }

  function typeLabel(type) {
    switch (type) {
      case "title": return "标题";
      case "equation": return "公式";
      case "table": return "表格";
      case "image": return "图表";
      default: return "正文";
    }
  }

  window.renderPageBlocks = function (blocks, showOriginal, emptyMessage) {
    const container = document.getElementById("blocks-container");
    const emptyEl = document.getElementById("empty-state");
    container.innerHTML = "";

    if (!blocks || blocks.length === 0) {
      emptyEl.style.display = "block";
      emptyEl.textContent = emptyMessage || "当前页暂无解析内容，请配置 MinerU 或点击顶部解析按钮。";
      return;
    }
    emptyEl.style.display = "none";

    for (const block of blocks) {
      const card = document.createElement("div");
      card.className = "paper-block type-" + (block.type || "text");
      card.setAttribute("data-block-id", block.blockId);

      const meta = document.createElement("div");
      meta.className = "block-meta";
      const badge = document.createElement("span");
      badge.className = "block-badge";
      badge.textContent = typeLabel(block.type);
      meta.appendChild(badge);

      const statusSpan = document.createElement("span");
      statusSpan.className = "streaming-dot";
      statusSpan.textContent = block.isStreaming ? "翻译中…" : "";
      meta.appendChild(statusSpan);
      card.appendChild(meta);

      const mainDiv = document.createElement("div");
      mainDiv.className = "translated-content";
      const primaryText = (block.translatedContent && block.translatedContent.trim().length > 0)
        ? block.translatedContent
        : block.rawContent;
      mainDiv.innerHTML = renderMarkdownHtml(primaryText);
      card.appendChild(mainDiv);

      if (showOriginal && block.translatedContent && block.translatedContent.trim().length > 0 && block.type !== "equation" && block.type !== "image") {
        const origDiv = document.createElement("div");
        origDiv.className = "original-content";
        origDiv.innerHTML = renderMarkdownHtml(block.rawContent);
        card.appendChild(origDiv);
      }

      card.addEventListener("click", function () {
        highlightElement(card);
        if (window.AndroidBridge && typeof window.AndroidBridge.onBlockClicked === "function") {
          window.AndroidBridge.onBlockClicked(block.blockId);
        }
      });

      container.appendChild(card);
      applyKatex(card);
    }
  };

  window.updateBlockStreaming = function (blockId, partialText, isStreaming) {
    const card = document.querySelector('[data-block-id="' + CSS.escape(blockId) + '"]');
    if (!card) return;
    const mainDiv = card.querySelector(".translated-content");
    const statusSpan = card.querySelector(".streaming-dot");
    if (mainDiv) {
      mainDiv.innerHTML = renderMarkdownHtml(partialText);
      applyKatex(mainDiv);
    }
    if (statusSpan) {
      statusSpan.textContent = isStreaming ? "翻译中…" : "";
    }
  };

  function highlightElement(card) {
    document.querySelectorAll(".paper-block.active-highlight").forEach(function (el) {
      el.classList.remove("active-highlight");
    });
    card.classList.add("active-highlight");
  }

  window.scrollToBlock = function (blockId) {
    const card = document.querySelector('[data-block-id="' + CSS.escape(blockId) + '"]');
    if (!card) return;
    highlightElement(card);
    card.scrollIntoView({ behavior: "smooth", block: "center" });
  };
})();

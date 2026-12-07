(function () {
  const md = typeof window.markdownit === "function"
    ? window.markdownit({
        html: true,
        linkify: true,
        typographer: false,
        breaks: true
      })
    : null;

  function renderMarkdown(text) {
    if (!text) return "";
    if (!md) {
      return text
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/\n/g, "<br/>");
    }

    const placeholders = [];
    function protect(regex, src) {
      return src.replace(regex, function (match) {
        const idx = placeholders.length;
        placeholders.push(match);
        return "@@MATH_" + idx + "@@";
      });
    }

    let safe = text;
    safe = protect(/\$\$([\s\S]+?)\$\$/g, safe);
    safe = protect(/\\\[([\s\S]+?)\\\]/g, safe);
    safe = protect(/\\\(([\s\S]+?)\\\)/g, safe);
    safe = protect(/\$([^\n$]+?)\$/g, safe);

    let html = md.render(safe);
    html = html.replace(/@@MATH_(\d+)@@/g, function (_, i) {
      return placeholders[Number(i)] || "";
    });
    return html;
  }

  function linkifyPageCitations(html, citedBlockIds) {
    return html.replace(/\[Page\s+(\d+)\]/gi, function (_, numStr) {
      const p1 = Number(numStr);
      const matchedBlock = (citedBlockIds || []).find(function (bid) {
        return bid.indexOf("_" + (p1 - 1) + "_") !== -1;
      }) || "";
      return '<button class="inline-cite" data-page="' + p1 + '" data-block="' + matchedBlock + '">Page ' + p1 + "</button>";
    });
  }

  function applyKatex(el) {
    if (typeof window.renderMathInElement === "function") {
      try {
        window.renderMathInElement(el, {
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
        console.warn("KaTeX chat warning:", e);
      }
    }
  }

  window.renderChatMessages = function (messages) {
    const root = document.getElementById("chat-root");
    root.innerHTML = "";

    for (const msg of (messages || [])) {
      const isUser = msg.role === "user";
      const row = document.createElement("div");
      row.className = "msg-row " + (isUser ? "user" : "assistant");

      const bubble = document.createElement("div");
      bubble.className = "bubble";

      const roleEl = document.createElement("div");
      roleEl.className = "role-label";
      roleEl.textContent = isUser ? "你" : "AI 学术助手";
      bubble.appendChild(roleEl);

      if (msg.imageUrl) {
        const img = document.createElement("img");
        img.className = "attach-img";
        img.src = msg.imageUrl;
        bubble.appendChild(img);
      }

      const body = document.createElement("div");
      body.className = "md-body";
      let html = renderMarkdown(msg.content || "");
      if (!isUser) {
        html = linkifyPageCitations(html, msg.citedBlockIds || []);
      }
      body.innerHTML = html;
      bubble.appendChild(body);

      if (!isUser && msg.pageCitations && msg.pageCitations.length > 0) {
        const citeBar = document.createElement("div");
        citeBar.className = "cite-bar";
        for (const c of msg.pageCitations) {
          const btn = document.createElement("button");
          btn.className = "cite-chip";
          btn.textContent = "跳转 Page " + c.page1Based;
          btn.setAttribute("data-page", String(c.page1Based));
          btn.setAttribute("data-block", c.blockId || "");
          citeBar.appendChild(btn);
        }
        bubble.appendChild(citeBar);
      }

      row.appendChild(bubble);
      root.appendChild(row);
      applyKatex(body);
    }

    root.querySelectorAll("[data-page]").forEach(function (btn) {
      btn.addEventListener("click", function () {
        const p1 = Number(btn.getAttribute("data-page") || "1");
        const bid = btn.getAttribute("data-block") || "";
        if (window.AndroidChatBridge && typeof window.AndroidChatBridge.onCitationClicked === "function") {
          window.AndroidChatBridge.onCitationClicked(p1, bid);
        }
      });
    });

    setTimeout(function () {
      window.scrollTo({ top: document.body.scrollHeight, behavior: "smooth" });
    }, 40);
  };
})();

(() => {
  const JWT_KEY = "newbank_genai_jwt";
  const CONV_KEY = "newbank_genai_conv";

  const jwtInput = document.getElementById("jwtInput");
  const jwtStatus = document.getElementById("jwtStatus");
  const saveJwtBtn = document.getElementById("saveJwtBtn");
  const clearJwtBtn = document.getElementById("clearJwtBtn");
  const conversationIdInput = document.getElementById("conversationIdInput");
  const streamToggle = document.getElementById("streamToggle");
  const clearConvBtn = document.getElementById("clearConvBtn");
  const healthBadge = document.getElementById("healthBadge");
  const corrIdText = document.getElementById("corrIdText");
  const modelBadge = document.getElementById("modelBadge");
  const messagesEl = document.getElementById("messages");
  const chatForm = document.getElementById("chatForm");
  const promptInput = document.getElementById("promptInput");
  const sendBtn = document.getElementById("sendBtn");
  const confirmationBanner = document.getElementById("confirmationBanner");
  const confirmSummary = document.getElementById("confirmSummary");
  const confirmMeta = document.getElementById("confirmMeta");
  const confirmApproveBtn = document.getElementById("confirmApproveBtn");
  const confirmCancelBtn = document.getElementById("confirmCancelBtn");

  let lastProposedPrompt = null;

  function init() {
    const savedJwt = sessionStorage.getItem(JWT_KEY) || "";
    if (savedJwt) {
      jwtInput.value = savedJwt;
      jwtStatus.textContent = "Bearer JWT active for this browser session.";
    }
    const savedConv = sessionStorage.getItem(CONV_KEY) || ("web-" + Math.random().toString(36).slice(2, 10));
    conversationIdInput.value = savedConv;
    sessionStorage.setItem(CONV_KEY, savedConv);
    checkHealth();
  }

  function getJwt() {
    return (sessionStorage.getItem(JWT_KEY) || "").trim();
  }

  function authHeaders(extra = {}) {
    const headers = { ...extra };
    const token = getJwt();
    if (token) {
      headers["Authorization"] = "Bearer " + token;
    }
    return headers;
  }

  function appendMessage(role, text) {
    const div = document.createElement("div");
    div.className = "msg msg-" + role;
    div.textContent = text;
    messagesEl.appendChild(div);
    messagesEl.scrollTop = messagesEl.scrollHeight;
    return div;
  }

  function showConfirmation(pending, originalPrompt) {
    if (!pending) {
      confirmationBanner.classList.add("hidden");
      return;
    }
    lastProposedPrompt = originalPrompt || "Confirm and execute the proposed banking action.";
    confirmSummary.textContent = pending.summary || pending.actionType;
    confirmMeta.textContent = `Action: ${pending.actionType} | Token: ${pending.token} | Expires: ${pending.expiresAt}`;
    confirmationBanner.classList.remove("hidden");
  }

  async function checkHealth() {
    try {
      const res = await fetch("/actuator/health");
      const corr = res.headers.get("X-Correlation-ID");
      if (corr) corrIdText.textContent = corr;
      if (res.ok) {
        const data = await res.json();
        healthBadge.textContent = data.status || "UP";
        healthBadge.className = "pill pill-ok";
      } else {
        healthBadge.textContent = "HTTP " + res.status;
        healthBadge.className = "pill pill-err";
      }
    } catch {
      healthBadge.textContent = "Unreachable";
      healthBadge.className = "pill pill-err";
    }
  }

  async function sendChat(message, confirmWrites) {
    const convId = conversationIdInput.value.trim();
    if (convId) sessionStorage.setItem(CONV_KEY, convId);

    appendMessage("user", confirmWrites ? `[Confirmed] ${message}` : message);
    sendBtn.disabled = true;

    const payload = {
      message,
      conversationId: convId || null,
      sessionId: null,
      confirmWrites: Boolean(confirmWrites)
    };

    try {
      if (streamToggle.checked && !confirmWrites) {
        await sendStream(payload);
      } else {
        await sendStandard(payload);
      }
    } catch (err) {
      appendMessage("error", err.message || "Request failed.");
    } finally {
      sendBtn.disabled = false;
    }
  }

  async function sendStandard(payload) {
    const idempotencyKey = (window.crypto && crypto.randomUUID) ? crypto.randomUUID() : String(Date.now());
    const res = await fetch("/chatclient", {
      method: "POST",
      headers: authHeaders({
        "Content-Type": "application/json",
        "Idempotency-Key": idempotencyKey
      }),
      body: JSON.stringify(payload)
    });
    const corr = res.headers.get("X-Correlation-ID");
    if (corr) corrIdText.textContent = corr;

    if (!res.ok) {
      const problem = await res.json().catch(() => ({}));
      throw new Error(`${problem.title || "Error"} (${res.status}): ${problem.detail || res.statusText}`);
    }

    const data = await res.json();
    if (data.conversationId) {
      conversationIdInput.value = data.conversationId;
      sessionStorage.setItem(CONV_KEY, data.conversationId);
    }
    modelBadge.textContent = `${data.model || "model"} (${data.latencyMs} ms)`;
    appendMessage("assistant", data.reply || "");
    showConfirmation(data.pendingConfirmation, payload.message);
  }

  async function sendStream(payload) {
    const res = await fetch("/chatclient/stream", {
      method: "POST",
      headers: authHeaders({ "Content-Type": "application/json" }),
      body: JSON.stringify(payload)
    });
    const corr = res.headers.get("X-Correlation-ID");
    if (corr) corrIdText.textContent = corr;

    if (!res.ok || !res.body) {
      const problem = await res.json().catch(() => ({}));
      throw new Error(`${problem.title || "Stream Error"} (${res.status}): ${problem.detail || res.statusText}`);
    }

    const bubble = appendMessage("assistant", "");
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const events = buffer.split("\n\n");
      buffer = events.pop() || "";
      for (const evt of events) {
        for (const line of evt.split("\n")) {
          if (line.startsWith("data:")) {
            bubble.textContent += line.slice(5).trimStart();
            messagesEl.scrollTop = messagesEl.scrollHeight;
          }
        }
      }
    }
  }

  saveJwtBtn.addEventListener("click", () => {
    const token = jwtInput.value.trim();
    if (token) {
      sessionStorage.setItem(JWT_KEY, token);
      jwtStatus.textContent = "Bearer JWT active for this browser session.";
    }
  });

  clearJwtBtn.addEventListener("click", () => {
    sessionStorage.removeItem(JWT_KEY);
    jwtInput.value = "";
    jwtStatus.textContent = "No token configured.";
  });

  clearConvBtn.addEventListener("click", async () => {
    const convId = conversationIdInput.value.trim();
    if (!convId) return;
    try {
      const res = await fetch(`/api/v1/conversations/${encodeURIComponent(convId)}`, {
        method: "DELETE",
        headers: authHeaders()
      });
      if (res.ok) {
        showConfirmation(null);
        appendMessage("system", `Cleared conversation '${convId}'.`);
      } else {
        appendMessage("error", `Failed to clear conversation (HTTP ${res.status}).`);
      }
    } catch (err) {
      appendMessage("error", err.message);
    }
  });

  confirmApproveBtn.addEventListener("click", async () => {
    const prompt = lastProposedPrompt || "Confirm and execute the proposed operation.";
    showConfirmation(null);
    await sendChat(prompt, true);
  });

  confirmCancelBtn.addEventListener("click", () => {
    showConfirmation(null);
  });

  document.querySelectorAll(".chip").forEach((chip) => {
    chip.addEventListener("click", () => {
      promptInput.value = chip.dataset.prompt || "";
      promptInput.focus();
    });
  });

  chatForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const msg = promptInput.value.trim();
    if (!msg) return;
    promptInput.value = "";
    await sendChat(msg, false);
  });

  init();
})();

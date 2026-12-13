
const $ = (s) => document.querySelector(s);

const messagesEl = $("#messages");
const form = $("#chatForm");
const input = $("#prompt");

let history = JSON.parse(
  localStorage.getItem("zenvora_history") || "[]"
);

function renderMessage(role, content) {
  const row = document.createElement("div");
  row.className = "message " + role;

  const bubble = document.createElement("div");
  bubble.className = "bubble";
  bubble.textContent = content;

  row.append(bubble);
  messagesEl.append(row);
  messagesEl.scrollTop = messagesEl.scrollHeight;
}

function refresh() {
  messagesEl.innerHTML = "";

  if (!history.length) {
    renderMessage(
      "assistant",
      "আসসালামু আলাইকুম! আমি ZENVORA। কীভাবে সাহায্য করতে পারি?"
    );
  } else {
    history.forEach(m =>
      renderMessage(m.role, m.content)
    );
  }
}

function saveHistory() {
  localStorage.setItem(
    "zenvora_history",
    JSON.stringify(history.slice(-30))
  );
}

async function send(text) {
  const value = text.trim();
  if (!value) return;

  history.push({
    role: "user",
    content: value
  });

  renderMessage("user", value);
  saveHistory();
  input.value = "";

  $("#sendBtn").disabled = true;
  $("#chatState").textContent = "Thinking...";

  try {
    const response = await fetch("/api/chat", {
      method: "POST",
      headers: {
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        messages: history.slice(-20)
      })
    });

    const data = await response.json();

    if (!response.ok) {
      throw new Error(data.detail || "AI connection error");
    }

    history.push({
      role: "assistant",
      content: data.reply
    });

    saveHistory();
    renderMessage("assistant", data.reply);

    $("#chatState").textContent = "Ready";

  } catch (error) {
    renderMessage(
      "assistant",
      "সমস্যা হয়েছে: " + error.message
    );

    $("#chatState").textContent = "Connection issue";

  } finally {
    $("#sendBtn").disabled = false;
  }
}

form.addEventListener("submit", e => {
  e.preventDefault();
  send(input.value);
});

$("#clearBtn").addEventListener("click", () => {
  history = [];
  saveHistory();
  refresh();
});

const SpeechRecognition =
  window.SpeechRecognition ||
  window.webkitSpeechRecognition;

if (SpeechRecognition) {
  const recognition = new SpeechRecognition();
  recognition.lang = "bn-BD";

  $("#micBtn").addEventListener("click", () => {
    recognition.start();
    $("#chatState").textContent = "Listening...";
  });

  recognition.onresult = event => {
    input.value =
      event.results[0][0].transcript;
    $("#chatState").textContent = "Ready";
  };

  recognition.onerror = () => {
    $("#chatState").textContent = "Voice unavailable";
  };
} else {
  $("#micBtn").disabled = true;
}

refresh();

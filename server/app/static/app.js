const presence = document.querySelector("#presence");
const presenceLabel = document.querySelector("#presence-label");
const statusCard = document.querySelector("#status-card");
const statusTitle = document.querySelector("#readiness-title");
const statusDetail = document.querySelector("#readiness-detail");
const checkedAt = document.querySelector("#checked-at");
const retry = document.querySelector("#retry");

function setState(state) {
  presence.dataset.state = state;
  statusCard.dataset.state = state;

  if (state === "online") {
    presenceLabel.textContent = "Online";
    statusTitle.textContent = "Jarvis is online";
    statusDetail.textContent = "Your private workspace is ready.";
    retry.hidden = true;
    return;
  }

  if (state === "offline") {
    presenceLabel.textContent = "Unavailable";
    statusTitle.textContent = "Jarvis is resting";
    statusDetail.textContent = "The workspace could not be reached. Try again in a moment.";
    retry.hidden = false;
    return;
  }

  presenceLabel.textContent = "Waking up";
  statusTitle.textContent = "Getting Jarvis ready";
  statusDetail.textContent = "Just a moment while your workspace wakes up.";
  retry.hidden = true;
}

async function checkAvailability() {
  setState("checking");
  checkedAt.textContent = "Checking now";

  try {
    const response = await fetch("/health", {
      headers: { Accept: "application/json" },
      cache: "no-store",
    });

    if (!response.ok) {
      throw new Error("Unavailable");
    }

    setState("online");
  } catch {
    setState("offline");
  } finally {
    checkedAt.textContent = `Checked ${new Intl.DateTimeFormat(undefined, {
      hour: "numeric",
      minute: "2-digit",
    }).format(new Date())}`;
  }
}

retry.addEventListener("click", checkAvailability);
checkAvailability();

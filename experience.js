(function () {
  const status = new URLSearchParams(window.location.search).get("status");
  const formStatus = document.querySelector("#form-status");
  if (status && formStatus) {
    formStatus.textContent = status;
    window.history.replaceState({}, "", `${window.location.pathname}${window.location.hash}`);
  }

  const motionQuery = window.matchMedia("(prefers-reduced-motion: reduce)");
  if (motionQuery.matches) {
    document.querySelectorAll(".reveal").forEach((element) => element.classList.add("is-visible"));
    return;
  }

  const interactiveSelector = [
    ".primary-cta",
    ".secondary-cta",
    ".info-card",
    ".photo-frame",
    ".day-block",
    ".seat-card",
    ".reservation-form",
    ".payment-lookup",
    ".route-card"
  ].join(",");

  function setTouchPoint(event) {
    const target = event.currentTarget;
    const rect = target.getBoundingClientRect();
    const point = event.touches ? event.touches[0] : event;
    const x = ((point.clientX - rect.left) / rect.width) * 100;
    const y = ((point.clientY - rect.top) / rect.height) * 100;
    target.style.setProperty("--touch-x", `${x}%`);
    target.style.setProperty("--touch-y", `${y}%`);
  }

  document.querySelectorAll(interactiveSelector).forEach((element) => {
    element.addEventListener("pointermove", setTouchPoint, { passive: true });
    element.addEventListener("touchstart", setTouchPoint, { passive: true });
  });

  const revealItems = document.querySelectorAll(".reveal");
  const revealObserver = new IntersectionObserver((entries) => {
    entries.forEach((entry) => {
      if (entry.isIntersecting) {
        entry.target.classList.add("is-visible");
      }
    });
  }, {
    rootMargin: "0px 0px -12% 0px",
    threshold: 0.16
  });

  revealItems.forEach((element, index) => {
    element.style.setProperty("--reveal-delay", `${Math.min(index % 5, 4) * 70}ms`);
    revealObserver.observe(element);
  });

})();

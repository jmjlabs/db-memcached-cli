(function () {
  const badge = document.getElementById("wasmStatus");
  const term = document.getElementById("terminalOut");
  const nodesBody = document.getElementById("nodesBody");
  const failoverEl = document.getElementById("failoverFlag");
  const scriptEl = document.getElementById("cliScript");

  const presets = {
    scatter: 'set tenant:kochi "edge-gateway-01"\nset tenant:mumbai "core-router-02"\nset tenant:chennai "transit-pop-03"\nset tenant:delhi "north-hub-04"\ngets tenant:kochi tenant:mumbai tenant:chennai tenant:delhi',
    route: 'route tenant:kochi\nroute tenant:mumbai\nroute tenant:chennai\nroute tenant:delhi',
    cas: 'set lock:leader 0 60 "node-a"\ngets lock:leader\ncas lock:leader 0 60 1 "node-b"',
    stats: 'stats'
  };

  document.querySelectorAll("[data-preset]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const s = presets[btn.dataset.preset];
      if (!s) return;
      scriptEl.value = s;
      dispatch("-1", false);
    });
  });

  document.getElementById("runBtn").addEventListener("click", () => dispatch("-1", false));
  document.getElementById("resetBtn").addEventListener("click", () => dispatch("-1", true));

  function dispatch(toggleIdx, resetFlag) {
    if (typeof window.jmjDemoDispatch !== "function") return;
    const res = JSON.parse(window.jmjDemoDispatch(JSON.stringify({
      script: scriptEl.value,
      toggle_node: toggleIdx,
      failover: failoverEl.value,
      reset: resetFlag ? "true" : "false"
    })));

    term.textContent = res.output;
    document.getElementById("mPoints").textContent = res.continuum_points + " pts";
    document.getElementById("mRemap").textContent = res.remap_pct + "% (~1/3)";

    nodesBody.innerHTML = "";
    (res.nodes || []).forEach((n, idx) => {
      const tr = document.createElement("tr");
      const st = n.down ? "<span class='pill-down'>DOWN</span>" : "<span class='pill-ok'>ONLINE</span>";
      tr.innerHTML =
        "<td>" + n.node + "</td>" +
        "<td>" + st + "</td>" +
        "<td>" + n.keys + "</td>" +
        "<td><button type='button' data-kill='" + idx + "'>" + (n.down ? "Restore" : "Take Offline") + "</button></td>";
      nodesBody.appendChild(tr);
    });

    nodesBody.querySelectorAll("[data-kill]").forEach((btn) => {
      btn.addEventListener("click", () => dispatch(btn.dataset.kill, false));
    });
  }

  try {
    if (typeof main === "function") {
      main([]);
    }
    badge.textContent = "TeaVM Java AOT Active";
    badge.classList.add("ready");
    dispatch("-1", false);
  } catch (err) {
    badge.textContent = "TeaVM Boot Error";
    term.textContent = "Failed to initialize teavm.js: " + err.message;
  }
})();

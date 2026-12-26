// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

var noteId = getFragmentParam("noteId");
var paragraphId = getFragmentParam("paragraphId");
var terminalChallenge = getFragmentParam("challenge");
var terminalProof = null;
var terminalAuthorizationRetry = null;
var terminalAuthorizationDeadline = null;
var terminalAuthorizationStarted = false;
var terminalAuthorizationFinished = false;
var terminalAuthorizationRequestCount = 0;
var terminalPageHidden = false;
var ws = null;
var TERMINAL_AUTHORIZATION_RETRY_MILLIS = 250;
var TERMINAL_AUTHORIZATION_MAX_REQUESTS = 10;
var TERMINAL_AUTHORIZATION_DEADLINE_MILLIS = 120000;

window.addEventListener("message", (event) => {
    let data = event.data;
    if (event.source !== window.parent || !data ||
        data.type !== "ZEPPELIN_TERMINAL_AUTH_RESPONSE" ||
        data.noteId !== noteId || data.paragraphId !== paragraphId ||
        data.challenge !== terminalChallenge || !data.proof ||
        terminalAuthorizationFinished || ws !== null) {
        return;
    }

    finishTerminalAuthorization();
    terminalProof = data.proof;
    connectTerminalWebSocket();
});

window.addEventListener("pagehide", () => {
    terminalPageHidden = true;
    finishTerminalAuthorization();
    if (ws !== null && typeof ws.close === "function" &&
        ws.readyState !== WebSocket.CLOSED) {
        ws.close();
    }
});

function finishTerminalAuthorization() {
    terminalAuthorizationFinished = true;
    if (terminalAuthorizationRetry !== null) {
        window.clearTimeout(terminalAuthorizationRetry);
        terminalAuthorizationRetry = null;
    }
    if (terminalAuthorizationDeadline !== null) {
        window.clearTimeout(terminalAuthorizationDeadline);
        terminalAuthorizationDeadline = null;
    }
}

function failTerminalAuthorization() {
    finishTerminalAuthorization();
    if (!terminalPageHidden && t && t.showOverlay) {
        t.showOverlay("Run this paragraph again to open a terminal.", 5000);
    }
}

function sendTerminalAuthorizationRequest() {
    if (terminalAuthorizationFinished || terminalPageHidden ||
        terminalAuthorizationRequestCount >= TERMINAL_AUTHORIZATION_MAX_REQUESTS) {
        return;
    }
    terminalAuthorizationRequestCount++;
    window.parent.postMessage({
        type: "ZEPPELIN_TERMINAL_AUTH_REQUEST",
        noteId: noteId,
        paragraphId: paragraphId,
        challenge: terminalChallenge
    }, "*");
    if (terminalAuthorizationRequestCount < TERMINAL_AUTHORIZATION_MAX_REQUESTS) {
        terminalAuthorizationRetry = window.setTimeout(
            sendTerminalAuthorizationRequest, TERMINAL_AUTHORIZATION_RETRY_MILLIS);
    }
}

function startTerminalAuthorization() {
    if (terminalAuthorizationStarted || terminalAuthorizationFinished) {
        return;
    }
    terminalAuthorizationStarted = true;
    if (!noteId || !paragraphId || !terminalChallenge) {
        failTerminalAuthorization();
        return;
    }
    terminalAuthorizationDeadline = window.setTimeout(
        failTerminalAuthorization, TERMINAL_AUTHORIZATION_DEADLINE_MILLIS);
    sendTerminalAuthorizationRequest();
}

function connectTerminalWebSocket() {
    if (terminalPageHidden) {
        return;
    }
    ws = new WebSocket("ws://" + location.host + "/terminal/");

    ws.onopen = () => {
        if (terminalPageHidden) {
            ws.close();
            return;
        }
        // alert("ws.onopen");
        // t.showOverlay("Connection established", 1000);
        app.onTerminalReady();
    }

    ws.onclose = (event) => {
        if (event.code === 1008) {
            t.showOverlay("Run this paragraph again to open a terminal.", 5000);
        }
    }

    ws.onmessage = (e) => {
        let data = JSON.parse(e.data);
        switch (data.type) {
            case "TERMINAL_PRINT":
                t.io.print(data.text);
        }
    }
}

function action(type, data) {
    let action = Object.assign({
        type
    }, data);

    return JSON.stringify(action);
}

let app = {
    onCommand(command) {
        if (ws && ws.readyState === WebSocket.OPEN) {
            ws.send(action("TERMINAL_COMMAND", {
                command
            }));
        }
    },
    resizeTerminal(columns, rows) {
        if (ws && ws.readyState === WebSocket.OPEN) {
            ws.send(action("TERMINAL_RESIZE", {
                columns, rows
            }));
        }
    },
    onTerminalReady() {
        // alert("TERMINAL_READY");
        ws.send(action("TERMINAL_READY", {
            noteId, paragraphId, challenge: terminalChallenge, proof: terminalProof
        }));
    }
};

var t = null;
function setupHterm() {
    // alert("setupHterm");

    hterm.defaultStorage = new lib.Storage.Memory();
    t = new hterm.Terminal();

    t.onTerminalReady = function() {
        // Create a new terminal IO object and give it the foreground.
        // (The default IO object just prints warning messages about unhandled
        // things to the the JS console.)
        const io = t.io.push();

        io.onVTKeystroke = (str) => {
            // Do something useful with str here.
            // For example, Secure Shell forwards the string onto the NaCl plugin.
            app.onCommand(str);
        };

        io.sendString = io.onVTKeystroke;

        io.onTerminalResize = (columns, rows) => {
            // React to size changes here.
            // Secure Shell pokes at NaCl, which eventually results in
            // some ioctls on the host.
            app.resizeTerminal(columns, rows);
        };

        // You can call io.push() to foreground a fresh io context, which can
        // be used to give control of the terminal to something else.  When that
        // thing is complete, should call io.pop() to restore control to the
        // previous io object.

        startTerminalAuthorization();
    };

    t.decorate(document.querySelector('#terminal'));
    t.installKeyboard();

    // TODO:(Xun) Support multiple style themes
    // t.getPrefs().set("cursor-color", "rgba(0, 0, 0, 0.75)");
    // t.getPrefs().set("cursor-blink", true);
    // t.getPrefs().set("background-color", "white");
    // t.getPrefs().set("foreground-color", "black");
    t.getPrefs().set("font-size", 12);

    var now = new Date()
    t.io.println('Last login: ' + now.toUTCString() + '\033[?25h');
}

function getFragmentParam(key) {
    var params = new URLSearchParams(location.hash.substring(1));
    return params.get(key);
};

// This will be whatever normal entry/initialization point your project uses.
window.onload = function () {
    lib.init(setupHterm);
};

package com.opencode.ide.ui.console;

import com.opencode.ide.client.OpencodeClient;
import com.opencode.ide.client.OpencodeException;
import com.opencode.ide.client.PtyLink;
import com.opencode.ide.client.PtyStream;
import com.opencode.ide.client.model.ShellExecutable;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.terminal.connector.ITerminalConnector;
import org.eclipse.terminal.connector.TerminalState;
import org.eclipse.terminal.control.ITerminalListener;
import org.eclipse.terminal.control.ITerminalViewControl;
import org.eclipse.terminal.control.TerminalTitleRequestor;
import org.eclipse.terminal.control.TerminalViewControlFactory;

/**
 * The interactive terminal pane (T-201, FR-CP-13; emulator host T-286): a modeless SWT window bound
 * to one PTY, hosted by the Eclipse terminal emulator control ({@code org.eclipse.terminal.control}
 * - the VT100 emulator: cursor addressing, colors, line wrapping, full key sequences). The PTY's
 * raw output stream feeds the emulator through {@link PtyTerminalConnector}; the emulator hands
 * complete keystrokes back as PTY stdin - the socket stays the only stdin channel ({@code GET
 * /api/pty/{id}/connect}, raw text frames both ways; {@code PUT /api/pty/{id}} is title/resize
 * only, and terminal resize rides that PUT with the pinned {@code {"size":{"rows","cols"}}} body -
 * see the connector).
 *
 * <p>Before T-286 the pane was a plain text output plus a line input field: line-based input only,
 * no ANSI rendering. The emulator control replaces that pair in the SAME seam - {@code
 * SessionDetailsView.chooseAndOpenTerminal} still calls {@link #start} (background, create + WS
 * connect) and {@link #open} (UI thread, build the window) unchanged.
 *
 * <p>Lifecycle: {@link #start} creates the PTY and connects the stream (BLOCKING - run it on a
 * background job; safe under {@link com.opencode.ide.ui.internal.ViewLoadSupport}'s retries: a
 * failed attempt removes the PTY it created and no pane exists yet); {@link #open} runs on the UI
 * thread, builds the window with the control (output that arrived meanwhile is buffered by the
 * {@link PtyLink} and flushed in order when the connector attaches its renderer) and closes the
 * link when the pane is disposed - socket close + PTY removal exactly once. When the service is
 * down, {@link #start} throws and the view's error callback shows the notice - no pane, no fake
 * terminal.
 */
public final class InteractiveTerminalDialog {

  private final Shell shell;
  private final ITerminalViewControl control;
  private final PtyLink link;

  /** One connected terminal: the link the pane renders/drives plus its id for status lines. */
  public record Terminal(String ptyId, PtyLink link) {}

  private InteractiveTerminalDialog(Shell shell, ITerminalViewControl control, PtyLink link) {
    this.shell = shell;
    this.control = control;
    this.link = link;
  }

  /**
   * Creates this session's PTY and connects its interactive stream. BLOCKS (REST create + WebSocket
   * handshake) - run on a background job; the caller opens the pane in its success callback (the UI
   * thread, ViewLoadSupport's delivery contract).
   *
   * @param client the server connection
   * @param sessionId the owning session; its working directory becomes the PTY cwd when known
   * @param title pane title / PTY title ({@code null} falls back to "terminal")
   * @return the connected terminal
   * @throws OpencodeException create/connect failures - a PTY created before a failed connect is
   *     removed here, so the caller's retry cannot leak one
   */
  public static Terminal start(OpencodeClient client, String sessionId, String title)
      throws OpencodeException {
    return start(client, sessionId, title, null);
  }

  /**
   * Same, with a caller-chosen shell (T-285's picker over {@code GET /api/config/shell}): a
   * non-blank {@code shellPath} is spawned verbatim; {@code null}/blank keeps the automatic default
   * (the first acceptable shell from the shell config, else the platform default - see {@link
   * #shellCommand}).
   *
   * @param client the server connection
   * @param sessionId the owning session; its working directory becomes the PTY cwd when known
   * @param title pane title / PTY title ({@code null} falls back to "terminal")
   * @param shellPath the shell executable to spawn ({@code null} = the automatic default)
   * @return the connected terminal
   * @throws OpencodeException create/connect failures - a PTY created before a failed connect is
   *     removed here, so the caller's retry cannot leak one
   */
  public static Terminal start(
      OpencodeClient client, String sessionId, String title, String shellPath)
      throws OpencodeException {
    String paneTitle = (title == null || title.isBlank()) ? "terminal" : title;
    String cwd = sessionDirectory(client, sessionId);
    String shell = (shellPath == null || shellPath.isBlank()) ? shellCommand(client) : shellPath;
    Map<String, Object> created = client.createPty(shell, List.of(), cwd, paneTitle);
    Object idValue = created.get("id");
    String ptyId = (idValue == null) ? null : String.valueOf(idValue);
    if (ptyId == null || ptyId.isBlank()) {
      throw new OpencodeException("opencode POST /api/pty succeeded without a pty id");
    }
    PtyLink link = new PtyLink();
    link.resizer(size -> updateQuietly(client, ptyId, size));
    try {
      PtyStream stream = client.connectPty(ptyId, link);
      link.attach(stream, () -> removeQuietly(client, ptyId));
    } catch (OpencodeException | RuntimeException e) {
      removeQuietly(client, ptyId);
      throw e;
    }
    return new Terminal(ptyId, link);
  }

  /**
   * Opens the pane over an already-connected terminal. MUST run on the UI thread (the view's
   * success callback does).
   *
   * @param parent the parent shell (the Session Details view's)
   * @param terminal the result of {@link #start}
   * @param title pane title ({@code null} falls back to the pty id)
   * @return the open dialog, or {@code null} when the parent is gone (the link is closed then)
   */
  public static InteractiveTerminalDialog open(Shell parent, Terminal terminal, String title) {
    if (parent == null || parent.isDisposed()) {
      terminal.link().close();
      return null;
    }
    Shell shell = new Shell(parent, SWT.SHELL_TRIM | SWT.MODELESS);
    String paneTitle = (title == null || title.isBlank()) ? terminal.ptyId() : title;
    shell.setText("Interactive terminal - " + paneTitle);
    GridLayout layout = new GridLayout(1, false);
    layout.marginWidth = 0;
    layout.marginHeight = 0;
    shell.setLayout(layout);

    PtyTerminalConnector connector = new PtyTerminalConnector(terminal.link());
    // the emulator control builds its own widget tree inside the shell; it hands user keystrokes
    // to the connector (PTY stdin) and renders PTY output the connector feeds it
    ITerminalViewControl control =
        TerminalViewControlFactory.makeControl(
            new PaneListener(shell), shell, new ITerminalConnector[] {connector});
    control.getRootControl().setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
    control.setCharset(StandardCharsets.UTF_8); // the WS transport delivers UTF-8 text frames

    InteractiveTerminalDialog dialog =
        new InteractiveTerminalDialog(shell, control, terminal.link());
    shell.addListener(
        SWT.Dispose,
        event -> {
          terminal.link().close(); // socket close + PTY removal, exactly once
          control.disposeTerminal();
        });
    shell.setSize(900, 600);
    shell.open();
    control.connectTerminal(); // wires the connector (renderer attach + CONNECTED), non-blocking
    control.setFocus();
    return dialog;
  }

  /**
   * @return the pane's shell (tests/callers that need to check it is still open).
   */
  public Shell shell() {
    return shell;
  }

  /**
   * @return the emulator control (tests/callers that need its state).
   */
  public ITerminalViewControl control() {
    return control;
  }

  /**
   * The pane's control listener: title changes from the PTY (OSC sequences) rename the window;
   * state changes are visible in the terminal itself (the link's closed/error notices render as
   * text), so they need no extra chrome.
   */
  private static final class PaneListener implements ITerminalListener {

    private final Shell shell;

    PaneListener(Shell shell) {
      this.shell = shell;
    }

    @Override
    public void setState(TerminalState state) {
      // rendered in the terminal text by the link's notices - nothing to mirror
    }

    @Override
    public void setTerminalSelectionChanged() {
      // no menu bar wired to the selection - nothing to do
    }

    @Override
    public void setTerminalTitle(String title, TerminalTitleRequestor requestor) {
      Display display = shell.getDisplay();
      if (display.isDisposed() || shell.isDisposed() || title == null || title.isBlank()) {
        return;
      }
      display.asyncExec(
          () -> {
            if (!shell.isDisposed()) {
              shell.setText("Interactive terminal - " + title);
            }
          });
    }
  }

  /**
   * The session's working directory (session list lookup); {@code null} on any failure - the
   * service then falls back to its own directory, which is the PTY default.
   */
  private static String sessionDirectory(OpencodeClient client, String sessionId) {
    if (sessionId == null || sessionId.isBlank()) {
      return null;
    }
    try {
      for (var session : client.getSessions()) {
        if (session != null && sessionId.equals(session.id())) {
          return session.directory();
        }
      }
    } catch (Exception e) {
      // discovery is a nicety - the PTY still starts without the session's cwd
    }
    return null;
  }

  /**
   * The first acceptable shell from {@code GET /api/config/shell}, else the platform default
   * ({@code cmd.exe} on Windows, {@code $SHELL}/{@code /bin/sh} elsewhere).
   */
  private static String shellCommand(OpencodeClient client) {
    try {
      List<ShellExecutable> shells = client.getShellConfig();
      for (ShellExecutable shell : shells) {
        if (shell != null
            && shell.acceptable()
            && shell.path() != null
            && !shell.path().isBlank()) {
          return shell.path();
        }
      }
    } catch (Exception e) {
      // discovery optional - fall through to the platform default
    }
    if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
      return "cmd.exe";
    }
    String shell = System.getenv("SHELL");
    return (shell == null || shell.isBlank()) ? "/bin/sh" : shell;
  }

  /** Removes the PTY off the UI thread (teardown - failures are logged, never thrown). */
  private static void removeQuietly(OpencodeClient client, String ptyId) {
    Thread cleanup =
        new Thread(
            () -> {
              try {
                client.removePty(ptyId);
              } catch (Exception e) {
                com.opencode.ide.ui.internal.UiActivator.getDefault()
                    .getLog()
                    .log(
                        new org.eclipse.core.runtime.Status(
                            org.eclipse.core.runtime.Status.WARNING,
                            com.opencode.ide.ui.internal.UiActivator.PLUGIN_ID,
                            "Failed to remove pty " + ptyId + " on close: " + e.getMessage(),
                            e));
              }
            },
            "pty-cleanup");
    cleanup.setDaemon(true);
    cleanup.start();
  }

  /**
   * Sends one resize ({@code PUT /api/pty/{id}}) OFF the emulator's size-callback thread - the SWT
   * resize source must never block on a REST round trip (failures are logged, never thrown; a
   * failed resize only means the shell keeps the previous size).
   */
  private static void updateQuietly(OpencodeClient client, String ptyId, PtyLink.Size size) {
    Thread resize =
        new Thread(
            () -> {
              try {
                client.updatePty(ptyId, size.rows(), size.cols());
              } catch (Exception e) {
                com.opencode.ide.ui.internal.UiActivator.getDefault()
                    .getLog()
                    .log(
                        new org.eclipse.core.runtime.Status(
                            org.eclipse.core.runtime.Status.WARNING,
                            com.opencode.ide.ui.internal.UiActivator.PLUGIN_ID,
                            "Failed to resize pty "
                                + ptyId
                                + " to "
                                + size.rows()
                                + "x"
                                + size.cols()
                                + ": "
                                + e.getMessage(),
                            e));
              }
            },
            "pty-resize");
    resize.setDaemon(true);
    resize.start();
  }
}

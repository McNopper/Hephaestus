package com.opencode.ide.ui.console;

import com.opencode.ide.client.PtyLink;
import com.opencode.ide.ui.internal.UiActivator;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.eclipse.core.runtime.Status;
import org.eclipse.terminal.connector.ISettingsStore;
import org.eclipse.terminal.connector.ITerminalConnector;
import org.eclipse.terminal.connector.ITerminalControl;
import org.eclipse.terminal.connector.TerminalState;

/**
 * The bridge that seats the live PTY WebSocket link ({@link PtyLink}, T-201) into the Eclipse
 * terminal emulator control (T-286): the control owns render and editing (VT100 emulation - cursor
 * addressing, colors, line wrapping - the plain text pane's limit), the link carries the bytes.
 *
 * <p>Direction wiring: PTY output arrives on the WS transport thread through the link's renderer
 * and is written into the control's remote-to-terminal stream (the emulator's designed producer
 * side); the control hands user keystrokes to {@link #getTerminalToRemoteStream} on the UI thread
 * and they are forwarded as one stdin frame per write to the link. The WebSocket stays the ONLY
 * stdin channel ({@code GET /api/pty/{id}/connect} raw text frames - {@code PUT /api/pty/{id}} is
 * title/resize only). Terminal resize IS forwarded over that PUT: the pinned body (T-287-probe-
 * openapi.json) is {@code {"title"?: string, "size": {"rows","cols"} required integer>0}} - the
 * control's size callback rides {@link PtyLink#resize} to the pane's wired consumer ({@link
 * #setTerminalSize}).
 *
 * <p>Teardown stays single-owner: the pane's dispose closes the link (socket close + PTY removal,
 * exactly once); {@link #disconnect} - which the control also calls on its own paths - is passive
 * and never closes the link.
 */
public final class PtyTerminalConnector implements ITerminalConnector {

  private final PtyLink link;

  /** Set in {@link #connect} (UI thread); read by the WS-thread renderer and the key path. */
  private volatile ITerminalControl control;

  /** Last size the control reported ({@code null} before the first resize callback). */
  private volatile String lastSize;

  public PtyTerminalConnector(PtyLink link) {
    this.link = link;
  }

  /**
   * Wires the already-connected link into the control and marks the terminal CONNECTED - the
   * WebSocket handshake happened in {@link InteractiveTerminalDialog#start} on a background job, so
   * there is nothing blocking left here (UI thread).
   */
  @Override
  public void connect(ITerminalControl terminal) {
    this.control = terminal;
    terminal.setState(TerminalState.CONNECTED);
    // WS transport thread -> emulator (the design's producer side); output that arrived before
    // this attach is buffered by the link and flushed in order right here
    link.renderer(
        text -> {
          ITerminalControl target = control;
          if (target == null) {
            return;
          }
          try {
            target.getRemoteToTerminalOutputStream().write(text.getBytes(charsetOf(target)));
          } catch (IOException e) {
            // the emulator's pipe is gone = the terminal is disposing; the pane already shows
            // the link's own closed notice - log and move on
            UiActivator.getDefault()
                .getLog()
                .log(
                    new Status(
                        Status.WARNING,
                        UiActivator.PLUGIN_ID,
                        "Terminal pipe closed while writing PTY output: " + e.getMessage(),
                        e));
          }
        });
  }

  /** Passive by contract - the pane's dispose owns the single teardown ({@link PtyLink#close}). */
  @Override
  public void disconnect() {
    control = null;
  }

  /**
   * One stdin frame per write: the control hands complete key sequences (its own encoding), the
   * frame text is the bytes in the terminal charset. Called on the UI thread; {@link
   * PtyLink#keystroke} drops (never throws) once the link ended.
   */
  @Override
  public OutputStream getTerminalToRemoteStream() {
    return new OutputStream() {
      @Override
      public void write(int b) {
        link.keystroke(new String(new byte[] {(byte) b}, charset()));
      }

      @Override
      public void write(byte[] buffer, int offset, int length) {
        link.keystroke(new String(buffer, offset, length, charset()));
      }
      // flush/close: no-ops - the link owns the transport
    };
  }

  /**
   * Forwards the resize to the PTY: the control reports {@code (newWidth, newHeight)} (the
   * connector convention - width/columns first, height/lines second), the link carries it to the
   * pane's wired update consumer, which makes it the pinned {@code PUT /api/pty/{id}} resize body
   * {@code {"size":{"rows":<lines>,"cols":<columns>}}} (operationId {@code pty.update}; the body
   * pin is T-287-probe-openapi.json - the earlier "no live-probed pin, do not forward" note was a
   * FALSE PREMISE, retracted 2026-12-15). The size also stays recorded for the status line. The
   * callback must not block: the consumer offloads the REST round trip; without a wired consumer
   * the report just lands in the summary.
   */
  @Override
  public void setTerminalSize(int columns, int lines) {
    lastSize = columns + "x" + lines;
    link.resize(lines, columns);
  }

  @Override
  public String getId() {
    return "opencode-pty";
  }

  @Override
  public String getName() {
    return "opencode PTY";
  }

  @Override
  public boolean isHidden() {
    return true; // no settings UI - the connector is built in code, not picked from a list
  }

  @Override
  public boolean isInitialized() {
    return true;
  }

  @Override
  public String getInitializationErrorMessage() {
    return null;
  }

  @Override
  public boolean isLocalEcho() {
    return false; // the remote shell echoes - a local echo would double every keystroke
  }

  @Override
  public void load(ISettingsStore store) {
    // no persisted settings - the connector is stateless beyond the live link
  }

  @Override
  public void save(ISettingsStore store) {
    // nothing to persist
  }

  @Override
  public void setDefaultSettings() {
    // nothing to reset
  }

  @Override
  public String getSettingsSummary() {
    if (control == null) {
      return "Not connected to the PTY stream.";
    }
    String size = (lastSize == null) ? "service default" : lastSize;
    return "Connected to the opencode PTY WebSocket stream (terminal size: " + size + ").";
  }

  /** No platform adapters - the connector is not an extension point surface. */
  @Override
  public <T> T getAdapter(Class<T> adapterType) {
    return null;
  }

  /** The terminal charset once connected (UTF-8 before - the control sets UTF-8 at creation). */
  private Charset charset() {
    ITerminalControl target = control;
    return charsetOf(target);
  }

  private static Charset charsetOf(ITerminalControl target) {
    if (target == null) {
      return StandardCharsets.UTF_8;
    }
    Charset charset = target.getCharset();
    return (charset == null) ? StandardCharsets.UTF_8 : charset;
  }
}

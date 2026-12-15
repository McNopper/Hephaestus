package com.opencode.ide.ui.console;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.opencode.ide.client.PtyLink;
import com.opencode.ide.client.PtyStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.terminal.connector.ITerminalControl;
import org.eclipse.terminal.connector.TerminalState;
import org.eclipse.terminal.control.TerminalTitleRequestor;
import org.junit.Test;

/**
 * T-286: the PTY-link-to-terminal-control bridge (no SWT widgets touched - the fake control is a
 * plain {@link ITerminalControl} implementation): PTY output reaches the emulator in order, the
 * emulator's keystrokes reach the link, the link stays open through the connector's passive
 * disconnect, and resize forwards through the wired consumer exactly as the pinned body wants.
 */
public class PtyTerminalConnectorTest {

  /** Fake transport: records keystrokes and close() calls (the PtyLinkTest fake, again). */
  private static final class FakeStream implements PtyStream {
    final List<String> sent = new ArrayList<>();
    boolean closed;

    @Override
    public void sendInput(String keystrokes) {
      sent.add(keystrokes);
    }

    @Override
    public void close() {
      closed = true;
    }
  }

  /** Fake control: records state and the bytes written into the emulator. */
  private static final class FakeControl implements ITerminalControl {
    final ByteArrayOutputStream remoteToTerminal = new ByteArrayOutputStream();
    final List<TerminalState> states = new ArrayList<>();
    Charset charset = StandardCharsets.UTF_8;

    @Override
    public TerminalState getState() {
      return states.isEmpty() ? TerminalState.CLOSED : states.get(states.size() - 1);
    }

    @Override
    public void setState(TerminalState state) {
      states.add(state);
    }

    @Override
    public void setupTerminal(Composite parent) {
      // the real control builds widgets; the bridge never calls this
    }

    @Override
    public Shell getShell() {
      return null;
    }

    @Override
    public void setCharset(Charset charset) {
      this.charset = charset;
    }

    @Override
    public Charset getCharset() {
      return charset;
    }

    @Override
    public void displayTextInTerminal(String text) {
      // not exercised by the bridge
    }

    @Override
    public ByteArrayOutputStream getRemoteToTerminalOutputStream() {
      return remoteToTerminal;
    }

    @Override
    public void setTerminalTitle(String title, TerminalTitleRequestor requestor) {
      // not exercised by the bridge
    }

    @Override
    public void setMsg(String message) {
      // not exercised by the bridge
    }

    @Override
    public void setConnectOnEnterIfClosed(boolean connectOnEnter) {
      // not exercised by the bridge
    }

    @Override
    public boolean isConnectOnEnterIfClosed() {
      return false;
    }

    @Override
    public void setVT100LineWrapping(boolean lineWrap) {
      // not exercised by the bridge
    }

    @Override
    public boolean isVT100LineWrapping() {
      return false;
    }

    @Override
    public void updateTerminalDimensions() {
      // not exercised by the bridge
    }
  }

  @Test
  public void connectMarksConnectedAndFlushesBufferedOutputInOrder() throws Exception {
    PtyLink link = new PtyLink();
    link.onOutput("hel");
    link.onOutput("lo");
    PtyTerminalConnector connector = new PtyTerminalConnector(link);
    FakeControl control = new FakeControl();

    connector.connect(control);

    assertEquals(TerminalState.CONNECTED, control.getState());
    assertEquals("hello", control.remoteToTerminal.toString(StandardCharsets.UTF_8));
  }

  @Test
  public void ptyOutputStreamsToTheEmulatorAsItArrives() throws Exception {
    PtyLink link = new PtyLink();
    PtyTerminalConnector connector = new PtyTerminalConnector(link);
    FakeControl control = new FakeControl();
    connector.connect(control);

    link.onOutput("\u001b[2J\u001b[H"); // clear-screen + home: sequences pass verbatim
    link.onOutput("$ ls");

    assertEquals(
        "\u001b[2J\u001b[H$ ls", control.remoteToTerminal.toString(StandardCharsets.UTF_8));
  }

  @Test
  public void keystrokesFromTheControlRideTheLink() throws Exception {
    PtyLink link = new PtyLink();
    FakeStream stream = new FakeStream();
    link.attach(stream, null);
    PtyTerminalConnector connector = new PtyTerminalConnector(link);

    connector.getTerminalToRemoteStream().write("ls\r".getBytes(StandardCharsets.UTF_8));

    assertEquals(List.of("ls\r"), stream.sent);
  }

  @Test
  public void keystrokesAfterTheLinkEndedAreDroppedNotThrown() throws Exception {
    PtyLink link = new PtyLink();
    FakeStream stream = new FakeStream();
    link.attach(stream, null);
    PtyTerminalConnector connector = new PtyTerminalConnector(link);
    link.close();

    connector.getTerminalToRemoteStream().write("x".getBytes(StandardCharsets.UTF_8));

    assertTrue(stream.sent.isEmpty());
  }

  @Test
  public void disconnectIsPassiveThePaneOwnsTheTeardown() {
    PtyLink link = new PtyLink();
    FakeStream stream = new FakeStream();
    link.attach(stream, null);
    PtyTerminalConnector connector = new PtyTerminalConnector(link);
    connector.connect(new FakeControl());

    connector.disconnect();

    assertFalse(link.isClosed());
    assertFalse(stream.closed);
  }

  @Test
  public void resizeFeedsTheWiredConsumerAndNeverThrowsUnwired() {
    PtyLink link = new PtyLink();
    PtyTerminalConnector connector = new PtyTerminalConnector(link);
    connector.connect(new FakeControl());

    // unwired: recorded for the summary, nothing forwarded, no throw
    connector.setTerminalSize(120, 30);
    assertTrue(connector.getSettingsSummary().contains("120x30"));

    // wired (the pane wires the PUT consumer in start): the emulator reports
    // (columns, lines); the pinned body wants rows=lines then cols=columns
    List<PtyLink.Size> sent = new ArrayList<>();
    link.resizer(sent::add);
    connector.setTerminalSize(120, 34);
    assertEquals(List.of(new PtyLink.Size(34, 120)), sent);

    // after the link ended: dropped, never thrown
    link.close();
    connector.setTerminalSize(80, 24);
    assertEquals(1, sent.size());
  }

  @Test
  public void summaryNamesTheConnectionState() {
    PtyLink link = new PtyLink();
    PtyTerminalConnector connector = new PtyTerminalConnector(link);

    assertTrue(connector.getSettingsSummary().startsWith("Not connected"));

    connector.connect(new FakeControl());
    assertTrue(connector.getSettingsSummary().contains("Connected"));
  }
}

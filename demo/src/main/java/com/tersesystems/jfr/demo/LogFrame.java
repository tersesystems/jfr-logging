package com.tersesystems.jfr.demo;

import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;

/**
 * The demo window: a bounded, read-only live log pane plus the demo controls. Every character in
 * the pane comes from a recorded JFR event; nothing here mirrors logging calls directly.
 */
final class LogFrame {

  /** Maximum characters kept in the pane; older text is trimmed from the top. */
  private static final int MAX_LOG_CHARS = 150_000;

  private final JFrame frame;
  private final JTextArea logArea = new JTextArea();
  private final JLabel statusLabel = new JLabel();
  private final JButton pauseButton = new JButton("Pause");
  private final JButton exceptionButton = new JButton("Trigger Exception");

  private final JButton dumpButton = new JButton("Dump JFR…");

  private long iterations;
  private boolean paused;
  private boolean closing;

  LogFrame() {
    logArea.setEditable(false);
    logArea.setLineWrap(true);
    logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
    logArea.setMargin(new Insets(8, 8, 8, 8));

    JPanel controls = new JPanel(new BorderLayout());
    JPanel buttons = new JPanel();
    buttons.add(pauseButton);
    buttons.add(exceptionButton);
    buttons.add(dumpButton);
    controls.add(buttons, BorderLayout.LINE_START);
    statusLabel.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
    controls.add(statusLabel, BorderLayout.CENTER);

    frame = new JFrame("JFR Log Demo - live log via JDK Flight Recorder");
    frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
    frame.setLayout(new BorderLayout());
    frame.add(new JScrollPane(logArea), BorderLayout.CENTER);
    frame.add(controls, BorderLayout.SOUTH);
    frame.setSize(900, 600);
    frame.setLocationRelativeTo(null);
    updateStatus();
  }

  void bind(
      Runnable requestClose,
      Runnable pause,
      Runnable resume,
      Runnable triggerException,
      Consumer<Path> dump) {
    dumpButton.addActionListener(event -> chooseDumpDestination(dump));
    pauseButton.addActionListener(
        event -> {
          if (paused) {
            resume.run();
          } else {
            pause.run();
          }
          paused = !paused;
          pauseButton.setText(paused ? "Resume" : "Pause");
          updateStatus();
        });
    exceptionButton.addActionListener(
        event -> {
          exceptionButton.setEnabled(false);
          triggerException.run();
        });
    frame.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosing(WindowEvent event) {
            closing = true;
            pauseButton.setEnabled(false);
            exceptionButton.setEnabled(false);
            dumpButton.setEnabled(false);
            updateStatus();
            requestClose.run();
          }
        });
  }

  private void chooseDumpDestination(Consumer<Path> dump) {
    var chooser = new JFileChooser();
    chooser.setDialogTitle("Save JFR Recording");
    chooser.setFileFilter(new FileNameExtensionFilter("JFR recordings (*.jfr)", "jfr"));
    chooser.setSelectedFile(new File("jfr-log-demo.jfr"));
    if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION || closing) {
      return;
    }
    Path destination = chooser.getSelectedFile().toPath().toAbsolutePath();
    if (!destination.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jfr")) {
      destination = destination.resolveSibling(destination.getFileName() + ".jfr");
    }
    if (Files.exists(destination)
        && JOptionPane.showConfirmDialog(
                frame,
                "Replace " + destination + "?",
                "Replace JFR Recording",
                JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION) {
      return;
    }
    if (!closing) {
      dumpButton.setEnabled(false);
      dumpButton.setText("Dumping JFR…");
      dump.accept(destination);
    }
  }

  void dumpFinished(Path destination, Exception failure) {
    if (closing) {
      return;
    }
    dumpButton.setText("Dump JFR…");
    JOptionPane.showMessageDialog(
        frame,
        failure == null
            ? "Saved " + destination
            : "Could not save " + destination + ":\n" + failure,
        "JFR Recording",
        failure == null ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
    dumpButton.setEnabled(!closing);
  }

  void dispose() {
    frame.dispose();
  }

  void show() {
    frame.setVisible(true);
  }

  /** Appends one delivered batch of log text, trimming the oldest lines. EDT only. */
  void appendLog(String batch) {
    Document document = logArea.getDocument();
    try {
      if (batch.length() > MAX_LOG_CHARS) {
        batch = batch.substring(batch.length() - MAX_LOG_CHARS);
      }
      int excess = document.getLength() + batch.length() - MAX_LOG_CHARS;
      if (excess > 0) {
        document.remove(0, Math.min(excess, document.getLength()));
      }
      document.insertString(document.getLength(), batch, null);
      logArea.setCaretPosition(document.getLength());
    } catch (BadLocationException ex) {
      throw new IllegalStateException("log pane update failed", ex);
    }
  }

  void setIterations(long iterations) {
    this.iterations = iterations;
    updateStatus();
  }

  void exceptionFinished() {
    exceptionButton.setEnabled(!closing);
  }

  private void updateStatus() {
    statusLabel.setText(
        String.format(
            "Iterations: %d | %s | JFR logs arrive in batches",
            iterations, closing ? "Closing…" : paused ? "Paused" : "Running"));
  }
}

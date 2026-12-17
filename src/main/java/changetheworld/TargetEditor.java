package changetheworld;

import java.awt.*;
import javax.swing.*;

/** Compact Host / Port / HTTPS popup shared by Router and its Test tab. */
final class TargetEditor {
  private TargetEditor() {}

  static String edit(Component parent, String current) {
    RouterPanel.Target parsed;
    try { parsed = RouterPanel.parseTarget(current); }
    catch (RuntimeException e) { parsed = new RouterPanel.Target("", "", 0); }
    JTextField host = new JTextField(parsed.host(), 24);
    JTextField port = new JTextField(parsed.port() == 0 ? "" : Integer.toString(parsed.port()), 8);
    JCheckBox https = new JCheckBox("Use HTTPS", parsed.scheme().equals("https"));
    JPanel fields = new JPanel(new GridBagLayout());
    add(fields, new JLabel("Host"), 0, 0);
    add(fields, host, 1, 0);
    add(fields, new JLabel("Port"), 0, 1);
    add(fields, port, 1, 1);
    add(fields, https, 1, 2);
    JPanel body = new JPanel(new BorderLayout(0, 10));
    body.add(new JLabel("Specify the server to which the request will be sent."), BorderLayout.NORTH);
    body.add(fields, BorderLayout.CENTER);
    while (true) {
      int choice = JOptionPane.showConfirmDialog(parent, body, "Configure target details",
          JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
      if (choice != JOptionPane.OK_OPTION) return null;
      String name = host.getText().trim(), number = port.getText().trim();
      try {
        int value = number.isEmpty() ? (https.isSelected() ? 443 : 80)
            : Integer.parseInt(number);
        if (name.isEmpty() || name.matches(".*[\\s/?#@:].*") || value < 1 || value > 65535)
          throw new IllegalArgumentException();
        return (https.isSelected() ? "https://" : "http://") + name + ":" + value;
      } catch (RuntimeException e) {
        JOptionPane.showMessageDialog(parent, "Enter a host and a port from 1 to 65535.",
            "Invalid target", JOptionPane.ERROR_MESSAGE);
      }
    }
  }

  private static void add(JPanel panel, JComponent component, int x, int y) {
    GridBagConstraints c = new GridBagConstraints();
    c.gridx = x; c.gridy = y; c.insets = new Insets(3, 4, 3, 4);
    c.fill = GridBagConstraints.HORIZONTAL; c.weightx = x == 1 ? 1 : 0;
    panel.add(component, c);
  }
}

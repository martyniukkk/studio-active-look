package dev.vitalii.keepactive;

import com.intellij.ide.ui.LafManagerListener;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.CaretVisualAttributes;
import com.intellij.openapi.editor.EditorSettings;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.view.EditorView;
import com.intellij.openapi.wm.impl.SquareStripeButton;
import com.intellij.ui.IslandsState;
import com.intellij.ui.JBColor;
import com.intellij.ui.scale.JBUIScale;

import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import java.awt.AWTEvent;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.ContainerEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.WindowEvent;
import java.awt.geom.GeneralPath;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Paint-only workaround for focus-dependent UI in the 261 Android Studio platform. */
public final class KeepActiveService implements Disposable {
  private static final Object ABSENT = new Object();
  private static final Color TRANSPARENT = new Color(0, 0, 0, 0);
  private static final String EDITOR_TABS_CLASS = "com.intellij.openapi.fileEditor.impl.EditorTabs";
  private static Field activeTabsField;

  private final Map<String, Object> savedDefaults = new HashMap<>();
  private final Map<String, Object> installedDefaults = new HashMap<>();
  private final Map<Window, WeakReference<Editor>> lastEditors = new WeakHashMap<>();
  private final Map<Window, VisualOverlay> overlays = new WeakHashMap<>();
  private final Map<SquareStripeButton, BufferedImage> stripeSnapshots = new WeakHashMap<>();
  private final Set<JComponent> forcedActiveTabs = Collections.newSetFromMap(new WeakHashMap<>());
  private final Set<Window> deactivatingWindows = Collections.newSetFromMap(new WeakHashMap<>());
  private final Map<Component, FocusListener> watchedFocusOwners = new WeakHashMap<>();
  private final Timer timer = new Timer(75, event -> refresh());
  private final AWTEventListener focusListener = this::onAwtEvent;
  private long lastStripeSnapshotNanos;
  private boolean installed;

  public void install() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::install);
      return;
    }
    if (installed) return;
    installed = true;
    applyThemeDefaults();
    ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(
      LafManagerListener.TOPIC,
      manager -> SwingUtilities.invokeLater(() -> {
        if (installed) {
          for (Map.Entry<String, Object> entry : installedDefaults.entrySet()) {
            if (UIManager.getDefaults().get(entry.getKey()) == entry.getValue()) {
              UIManager.put(entry.getKey(), null);
            }
          }
          savedDefaults.clear();
          installedDefaults.clear();
          applyThemeDefaults();
        }
      })
    );
    Toolkit.getDefaultToolkit().addAWTEventListener(
      focusListener, AWTEvent.FOCUS_EVENT_MASK | AWTEvent.WINDOW_EVENT_MASK |
        AWTEvent.CONTAINER_EVENT_MASK);
    rememberEditor(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
    for (Window window : Window.getWindows()) {
      rememberEditor(window.getMostRecentFocusOwner());
      discoverStripeButtons(window);
    }
    timer.start();
    refresh();
  }

  private void onAwtEvent(AWTEvent event) {
    if (event instanceof ContainerEvent containerEvent &&
             containerEvent.getID() == ContainerEvent.COMPONENT_ADDED) {
      discoverStripeButtons(containerEvent.getChild());
    }
    else if (event instanceof FocusEvent focus && focus.getID() == FocusEvent.FOCUS_GAINED) {
      Window window = SwingUtilities.getWindowAncestor(focus.getComponent());
      if (window != null) deactivatingWindows.remove(window);
      if (!rememberEditor(focus.getComponent())) {
        if (window != null) lastEditors.remove(window);
      }
    }
    else if (event instanceof FocusEvent focus && focus.getID() == FocusEvent.FOCUS_LOST) {
      rememberEditor(focus.getComponent());
      Window window = SwingUtilities.getWindowAncestor(focus.getComponent());
      Window next = focus.getOppositeComponent() == null ? null :
        SwingUtilities.getWindowAncestor(focus.getOppositeComponent());
      if (window != null && window != next) {
        deactivatingWindows.add(window);
        refresh();
        Timer correction = new Timer(500, correctionEvent -> {
          if (installed && window.isActive()) {
            deactivatingWindows.remove(window);
            refresh();
          }
        });
        correction.setRepeats(false);
        correction.start();
      }
    }
    else if (event instanceof WindowEvent windowEvent &&
             (windowEvent.getID() == WindowEvent.WINDOW_ACTIVATED ||
              windowEvent.getID() == WindowEvent.WINDOW_DEACTIVATED ||
              windowEvent.getID() == WindowEvent.WINDOW_OPENED)) {
      if (windowEvent.getID() == WindowEvent.WINDOW_DEACTIVATED) {
        deactivatingWindows.add(windowEvent.getWindow());
      }
      else if (windowEvent.getID() == WindowEvent.WINDOW_ACTIVATED) {
        deactivatingWindows.remove(windowEvent.getWindow());
      }
      if (windowEvent.getID() == WindowEvent.WINDOW_OPENED) {
        discoverStripeButtons(windowEvent.getWindow());
      }
      refresh();
      SwingUtilities.invokeLater(this::refresh);
    }
  }

  private void discoverStripeButtons(Component component) {
    if (component instanceof SquareStripeButton button) {
      stripeSnapshots.putIfAbsent(button, null);
    }
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) discoverStripeButtons(child);
    }
  }

  private boolean rememberEditor(Component focusComponent) {
    if (focusComponent == null) return false;
    for (Editor editor : EditorFactory.getInstance().getAllEditors()) {
      if (editor.isDisposed() || editor.isViewer()) continue;
      JComponent content = editor.getContentComponent();
      if (focusComponent == content || SwingUtilities.isDescendingFrom(focusComponent, content)) {
        Window window = SwingUtilities.getWindowAncestor(content);
        if (window != null) lastEditors.put(window, new WeakReference<>(editor));
        watchFocusOwner(focusComponent, editor);
        return true;
      }
    }
    return false;
  }

  private void watchFocusOwner(Component focusComponent, Editor editor) {
    if (watchedFocusOwners.containsKey(focusComponent)) return;
    WeakReference<Editor> reference = new WeakReference<>(editor);
    FocusListener listener = new FocusAdapter() {
      @Override
      public void focusLost(FocusEvent event) {
        Editor current = reference.get();
        if (installed && current != null && !current.isDisposed()) {
          onEditorFocusLost(event, current);
        }
      }
    };
    focusComponent.addFocusListener(listener);
    watchedFocusOwners.put(focusComponent, listener);
  }

  private void onEditorFocusLost(FocusEvent event, Editor editor) {
    Window window = SwingUtilities.getWindowAncestor(event.getComponent());
    Component opposite = event.getOppositeComponent();
    Window nextWindow = opposite == null ? null : SwingUtilities.getWindowAncestor(opposite);
    if (window == null || window == nextWindow) return;
    // Component focus listeners run after Android Studio's global focus listener.
    // Its second check is queued with invokeLater, so queue ours after that check.
    keepSelectedTabActive(editor.getContentComponent());
    SwingUtilities.invokeLater(() -> {
      if (installed && !editor.isDisposed()) keepSelectedTabActive(editor.getContentComponent());
    });
  }

  private void applyThemeDefaults() {
    // 1 means fully opaque painting in IslandsInactiveFrameGraphics2D.
    override("Island.inactiveAlpha", 1.0f);
    override("EditorTabs.inactiveMaskColor", TRANSPARENT);
    copy("EditorTabs.inactiveUnderlinedTabBackground", "EditorTabs.underlinedTabBackground");
    copy("EditorTabs.inactiveUnderlinedTabBorderColor", "EditorTabs.underlinedBorderColor");
    copy("EditorTabs.hoverInactiveBackground", "EditorTabs.hoverBackground");
    copy("Tree.selectionInactiveBackground", "Tree.selectionBackground");
    copy("Tree.selectionInactiveForeground", "Tree.selectionForeground");
    Object header = UIManager.get("ToolWindow.Header.background");
    if (header == null) header = UIManager.get("ToolWindow.background");
    if (header != null) override("ToolWindow.Header.inactiveBackground", header);
    for (Window window : Window.getWindows()) {
      if (window.isDisplayable()) window.repaint();
    }
  }

  private void copy(String target, String source) {
    Object value = UIManager.get(source);
    if (value != null) override(target, value);
  }

  private void override(String key, Object value) {
    Object old = UIManager.getDefaults().get(key);
    savedDefaults.putIfAbsent(key, old == null ? ABSENT : old);
    installedDefaults.put(key, value);
    UIManager.put(key, value);
  }

  private void refresh() {
    if (!installed) return;
    Iterator<Map.Entry<Window, WeakReference<Editor>>> it = lastEditors.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<Window, WeakReference<Editor>> entry = it.next();
      Window window = entry.getKey();
      Editor editor = entry.getValue().get();
      if (window == null || !window.isDisplayable() || editor == null || editor.isDisposed()) {
        it.remove();
      }
    }
    updateStripeSnapshots();
    for (Window window : Window.getWindows()) {
      if (!window.isDisplayable()) {
        removeOverlay(window);
        continue;
      }
      Editor editor = editorFor(window);
      boolean hasStripe = hasStripeSnapshot(window);
      VisualOverlay overlay = overlays.get(window);
      if (editor == null && !hasStripe) {
        removeOverlay(window);
        continue;
      }
      if (!isVisuallyInactive(window)) {
        if (overlay != null) {
          overlay.setEditor(null);
          overlay.setVisible(false);
        }
        continue;
      }
      if (editor != null) keepSelectedTabActive(editor.getContentComponent());
      JRootPane root = SwingUtilities.getRootPane(window);
      if (root == null) continue;
      JLayeredPane pane = root.getLayeredPane();
      if (overlay == null || overlay.getParent() != pane) {
        removeOverlay(window);
        overlay = new VisualOverlay(window);
        pane.add(overlay, JLayeredPane.PALETTE_LAYER);
        overlays.put(window, overlay);
      }
      boolean wasVisible = overlay.isVisible();
      boolean boundsChanged = overlay.getWidth() != pane.getWidth() ||
        overlay.getHeight() != pane.getHeight();
      overlay.setEditor(editor);
      overlay.setBounds(0, 0, pane.getWidth(), pane.getHeight());
      overlay.setVisible(true);
      if (editor != null || !wasVisible || boundsChanged || overlay.passiveRepaintDue()) {
        overlay.repaint();
      }
    }
  }

  private boolean isVisuallyInactive(Window window) {
    return !window.isActive() || deactivatingWindows.contains(window);
  }

  private Editor editorFor(Window window) {
    WeakReference<Editor> reference = lastEditors.get(window);
    Editor editor = reference == null ? null : reference.get();
    return editor != null && !editor.isDisposed() && !editor.isViewer() &&
      editor.getContentComponent().isShowing() ? editor : null;
  }

  private void updateStripeSnapshots() {
    long now = System.nanoTime();
    boolean recapture = now - lastStripeSnapshotNanos >= 300_000_000L;
    Iterator<Map.Entry<SquareStripeButton, BufferedImage>> it = stripeSnapshots.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<SquareStripeButton, BufferedImage> entry = it.next();
      SquareStripeButton button = entry.getKey();
      if (button == null || !button.isDisplayable()) {
        it.remove();
        continue;
      }
      Window window = SwingUtilities.getWindowAncestor(button);
      if (window == null || isVisuallyInactive(window)) continue;
      if (button.isShowing() && button.isFocused() &&
          button.getWidth() > 0 && button.getHeight() > 0) {
        if (recapture || entry.getValue() == null) entry.setValue(snapshot(button));
      }
      else {
        entry.setValue(null);
      }
    }
    if (recapture) lastStripeSnapshotNanos = now;
  }

  private static BufferedImage snapshot(SquareStripeButton button) {
    double scale = button.getGraphicsConfiguration() == null ? 1.0 :
      button.getGraphicsConfiguration().getDefaultTransform().getScaleX();
    int width = Math.max(1, (int) Math.ceil(button.getWidth() * scale));
    int height = Math.max(1, (int) Math.ceil(button.getHeight() * scale));
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = image.createGraphics();
    try {
      graphics.scale(scale, scale);
      button.paint(graphics);
    }
    finally {
      graphics.dispose();
    }
    return image;
  }

  private boolean hasStripeSnapshot(Window window) {
    for (Map.Entry<SquareStripeButton, BufferedImage> entry : stripeSnapshots.entrySet()) {
      if (entry.getValue() != null && SwingUtilities.getWindowAncestor(entry.getKey()) == window) {
        return true;
      }
    }
    return false;
  }

  /** Keep the selected tab active until the platform updates its focus state again. */
  private void keepSelectedTabActive(JComponent content) {
    for (Component current = content; current != null; current = current.getParent()) {
      if (!EDITOR_TABS_CLASS.equals(current.getClass().getName())) continue;
      try {
        if (activeTabsField == null) {
          activeTabsField = current.getClass().getDeclaredField("isActive");
          activeTabsField.setAccessible(true);
        }
        if (!activeTabsField.getBoolean(current)) {
          activeTabsField.setBoolean(current, true);
          forcedActiveTabs.add((JComponent) current);
          current.repaint();
        }
      }
      catch (ReflectiveOperationException | RuntimeException ignored) {
        // The theme overrides still work if a future IDE changes this implementation detail.
      }
      return;
    }
  }

  private void removeOverlay(Window window) {
    VisualOverlay overlay = overlays.remove(window);
    if (overlay != null) overlay.setEditor(null);
    if (overlay != null && overlay.getParent() != null) {
      java.awt.Container parent = overlay.getParent();
      parent.remove(overlay);
      parent.repaint();
    }
  }

  @Override
  public void dispose() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::dispose);
      return;
    }
    if (!installed) return;
    installed = false;
    timer.stop();
    Toolkit.getDefaultToolkit().removeAWTEventListener(focusListener);
    for (Map.Entry<Component, FocusListener> entry : watchedFocusOwners.entrySet()) {
      entry.getKey().removeFocusListener(entry.getValue());
    }
    watchedFocusOwners.clear();
    for (Window window : overlays.keySet().toArray(new Window[0])) removeOverlay(window);
    stripeSnapshots.clear();
    deactivatingWindows.clear();
    for (JComponent tabs : forcedActiveTabs.toArray(new JComponent[0])) {
      if (!tabs.isDisplayable()) continue;
      try {
        // updateActive recomputes the real focus state and restores tab scroll activity.
        tabs.getClass().getMethod("updateActive").invoke(tabs);
      }
      catch (ReflectiveOperationException | RuntimeException ignored) {
        // A future platform may remove this internal method.
      }
    }
    forcedActiveTabs.clear();
    for (Map.Entry<String, Object> entry : savedDefaults.entrySet()) {
      String key = entry.getKey();
      if (UIManager.getDefaults().get(key) == installedDefaults.get(key)) {
        UIManager.put(key, entry.getValue() == ABSENT ? null : entry.getValue());
      }
    }
    savedDefaults.clear();
    installedDefaults.clear();
    lastEditors.clear();
  }

  private final class VisualOverlay extends JComponent {
    private final Window window;
    private Editor editor;
    private long lastPassiveRepaintNanos;

    private VisualOverlay(Window window) {
      this.window = window;
      setOpaque(false);
      setFocusable(false);
    }

    void setEditor(Editor editor) {
      this.editor = editor;
    }

    boolean passiveRepaintDue() {
      long now = System.nanoTime();
      if (now - lastPassiveRepaintNanos < 500_000_000L) return false;
      lastPassiveRepaintNanos = now;
      return true;
    }

    @Override
    public boolean contains(int x, int y) {
      return false; // Never intercept a click destined for Android Studio.
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      if (!isVisuallyInactive(window)) return;
      for (Map.Entry<SquareStripeButton, BufferedImage> entry : stripeSnapshots.entrySet()) {
        SquareStripeButton button = entry.getKey();
        BufferedImage image = entry.getValue();
        if (image == null || !button.isShowing() ||
            SwingUtilities.getWindowAncestor(button) != window) continue;
        Point point = SwingUtilities.convertPoint(button, 0, 0, this);
        graphics.drawImage(image, point.x, point.y, button.getWidth(), button.getHeight(), null);
      }
      paintCaret(graphics);
    }

    private void paintCaret(Graphics graphics) {
      Editor e = editor;
      if (!(e instanceof EditorImpl impl) || e.isDisposed() || !e.getContentComponent().isShowing()) return;
      Window window = SwingUtilities.getWindowAncestor(e.getContentComponent());
      if (window == null || window.isActive()) return;
      EditorSettings settings = e.getSettings();
      float opacity = blinkOpacity(settings);
      if (opacity <= 0) return;
      EditorImpl.CaretRectangle[] locations = impl.getCaretLocations(false);
      if (locations == null) return;

      Graphics2D g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setComposite(AlphaComposite.SrcOver.derive(opacity));
        JComponent content = e.getContentComponent();
        Point origin = SwingUtilities.convertPoint(content, 0, 0, this);
        g.translate(origin.x, origin.y);
        Rectangle visible = content.getVisibleRect();
        g.clip(visible);
        Color base = e.getColorsScheme().getColor(EditorColors.CARET_COLOR);
        if (base == null) base = JBColor.isBright() ? Color.BLACK : Color.WHITE;
        EditorView view = impl.getView();
        int height = view.getCaretHeight();
        int topOverhang = settings.isFullLineHeightCursor() ? 0 : view.getTopOverhang();
        int leftInset = content.getInsets().left;
        for (EditorImpl.CaretRectangle location : locations) {
          Caret caret = location.myCaret;
          if (caret != null && !caret.isValid()) continue;
          float pointX = (float) location.myPoint.getX();
          float y = (int) location.myPoint.getY() - topOverhang;
          float geometryWidth = location.myWidth;
          boolean rtl = location.myIsRtl;
          float blockX = Math.max(leftInset, rtl ? pointX - geometryWidth : pointX);
          if (!visible.intersects(blockX, y, Math.max(2, geometryWidth), height)) continue;
          CaretVisualAttributes attributes = caret == null ?
            CaretVisualAttributes.getDefault() : caret.getVisualAttributes();
          Color color = attributes.getColor();
          g.setColor(color == null ? base : color);
          CaretVisualAttributes.Shape shape = attributes.getShape();
          if (shape == CaretVisualAttributes.Shape.DEFAULT) {
            shape = impl.isInsertMode() == settings.isBlockCursor() ?
              CaretVisualAttributes.Shape.BLOCK : CaretVisualAttributes.Shape.BAR;
          }
          if (shape == CaretVisualAttributes.Shape.BAR) {
            float width = Math.max(1f,
              JBUIScale.scale(attributes.getWidth(settings.getLineCursorWidth())) * impl.getScale());
            float x = rtl ? pointX - width : pointX;
            if (x > leftInset && width > 1) x -= 1f / JBUIScale.sysScale(g);
            paintBar(g, x, y, width, height);
          }
          else if (shape == CaretVisualAttributes.Shape.BOX) {
            g.draw(new Rectangle2D.Float(blockX, y, geometryWidth, height));
          }
          else if (shape == CaretVisualAttributes.Shape.BLOCK) {
            g.fill(new Rectangle2D.Float(blockX, y, geometryWidth, height));
            paintBlockText(g, impl, caret, base, blockX, y, topOverhang);
          }
          else if (shape == CaretVisualAttributes.Shape.UNDERSCORE) {
            float thickness = Math.max(1f, (int) (height * attributes.getThickness()));
            g.fill(new Rectangle2D.Float(blockX, y + height - thickness, geometryWidth, thickness));
          }
        }
      }
      finally {
        g.dispose();
      }
    }

    private static float blinkOpacity(EditorSettings settings) {
      if (!settings.isBlinkCaret()) return 1f;
      int period = Math.max(200, settings.getCaretBlinkPeriod());
      long phase = System.currentTimeMillis() % (period * 2L);
      if (!settings.isSmoothCaretBlinking()) return phase < period ? 1f : 0f;
      float fade = Math.min(100f, period / 4f);
      if (phase < period - fade) return 1f;
      if (phase < period + fade) return (period + fade - phase) / (2f * fade);
      if (phase < 2L * period - fade) return 0f;
      return (phase - (2L * period - fade)) / (2f * fade);
    }

    private static void paintBar(Graphics2D g, float x, float y, float width, float height) {
      float radius = IslandsState.Companion.isEnabled() ? Math.min(width / 2f, 3f) : 0f;
      GeneralPath path = new GeneralPath();
      path.moveTo(x, y + radius);
      path.quadTo(x, y, x + radius, y);
      path.lineTo(x + width - radius, y);
      path.quadTo(x + width, y, x + width, y + radius);
      path.lineTo(x + width, y + height - radius);
      path.quadTo(x + width, y + height, x + width - radius, y + height);
      path.lineTo(x + radius, y + height);
      path.quadTo(x, y + height, x, y + height - radius);
      path.closePath();
      g.fill(path);
    }

    private static void paintBlockText(Graphics2D g, EditorImpl editor, Caret caret,
                                       Color caretColor, float x, float y, int topOverhang) {
      if (caret == null) return;
      int offset = caret.getOffset();
      CharSequence text = editor.getDocument().getCharsSequence();
      if (offset < 0 || offset >= text.length()) return;
      char ch = text.charAt(offset);
      if (Character.isWhitespace(ch) || Character.isISOControl(ch)) return;
      String glyph = String.valueOf(ch);
      if (Character.isHighSurrogate(ch) && offset + 1 < text.length() &&
          Character.isLowSurrogate(text.charAt(offset + 1))) {
        glyph += text.charAt(offset + 1);
      }
      g.setFont(editor.getColorsScheme().getFont(EditorFontType.PLAIN));
      g.setColor((caretColor.getRed() * 299 + caretColor.getGreen() * 587 +
        caretColor.getBlue() * 114) < 128000 ? Color.WHITE : Color.BLACK);
      g.drawString(glyph, x, y + topOverhang + editor.getView().getAscent());
    }
  }
}

"""SecureCam design tokens + global Qt stylesheet (dark slate, cyan / emerald accents)."""

BG = "#0F172A"
CARD = "#1E293B"
CARD_HI = "#273449"
STROKE = "#334155"
CYAN = "#38BDF8"
CYAN_HI = "#7DD3FC"
ON_CYAN = "#04202E"
EMERALD = "#10B981"
EMERALD_HI = "#34D399"
AMBER = "#F59E0B"
RED = "#EF4444"
RED_HI = "#F87171"
TEXT = "#F1F5F9"
MUTED = "#94A3B8"

QSS = f"""
* {{ font-family: "Segoe UI", "Inter", sans-serif; font-size: 13px; }}
QMainWindow, QDialog {{ background: {BG}; }}
QWidget {{ color: {TEXT}; }}
QLabel {{ background: transparent; }}
QFrame#card {{ background: {CARD}; border-radius: 18px; }}
QFrame#topbar {{ background: {CARD}; border-radius: 16px; }}
QLabel#title {{ font-size: 15px; font-weight: 700; }}
QLabel#h1 {{ font-size: 20px; font-weight: 700; }}
QLabel#section {{ color: {MUTED}; font-size: 11px; font-weight: 700; letter-spacing: 1px; }}
QLabel#muted {{ color: {MUTED}; }}
QLabel#pin {{ font-size: 34px; font-weight: 800; letter-spacing: 6px; color: {CYAN}; }}
QLineEdit, QComboBox {{
    background: {BG}; border: 1px solid {STROKE}; border-radius: 10px; padding: 8px 10px;
    selection-background-color: {CYAN}; selection-color: {ON_CYAN};
}}
QLineEdit:focus, QComboBox:focus {{ border: 1px solid {CYAN}; }}
QComboBox::drop-down {{ border: none; width: 24px; }}
QComboBox QAbstractItemView {{
    background: {CARD}; border: 1px solid {STROKE}; selection-background-color: {CARD_HI}; outline: 0;
}}
QProgressBar {{ background: {BG}; border: none; border-radius: 4px; max-height: 8px; min-height: 8px; }}
QProgressBar::chunk {{ background: {EMERALD}; border-radius: 4px; }}
QMenu {{ background: {CARD}; border: 1px solid {STROKE}; border-radius: 10px; padding: 6px; }}
QMenu::item {{ padding: 8px 22px; border-radius: 6px; }}
QMenu::item:selected {{ background: {CARD_HI}; }}
QMenu::item:disabled {{ color: {MUTED}; }}
QMenu::separator {{ height: 1px; background: {STROKE}; margin: 6px 4px; }}
QToolTip {{ background: {CARD}; color: {TEXT}; border: 1px solid {STROKE}; padding: 4px 8px; }}
"""

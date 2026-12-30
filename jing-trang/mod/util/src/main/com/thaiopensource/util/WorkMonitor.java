package com.thaiopensource.util;

/**
 * Lets an application stop work that takes too long, by throwing an exception from the check that it sets.
 */
public class WorkMonitor {
  private static final int CHARS_PER_CHECK = 1024;

  private static volatile Runnable check;

  private WorkMonitor() { }

  public static void setCheck(Runnable check) {
    WorkMonitor.check = check;
  }

  /**
   * Returns the same characters, in a form that calls the check as they're read. A regular expression can read them
   * any number of times.
   */
  public static CharSequence monitor(CharSequence chars) {
    Runnable check = WorkMonitor.check;
    return check == null ? chars : new MonitoredChars(chars, check);
  }

  private static class MonitoredChars implements CharSequence {
    private final CharSequence chars;
    private final Runnable check;
    private int charsRead = 0;

    MonitoredChars(CharSequence chars, Runnable check) {
      this.chars = chars;
      this.check = check;
    }

    public char charAt(int index) {
      if (++charsRead == CHARS_PER_CHECK) {
        charsRead = 0;
        check.run();
      }
      return chars.charAt(index);
    }

    public int length() {
      return chars.length();
    }

    public CharSequence subSequence(int start, int end) {
      return new MonitoredChars(chars.subSequence(start, end), check);
    }

    public String toString() {
      return chars.toString();
    }
  }
}

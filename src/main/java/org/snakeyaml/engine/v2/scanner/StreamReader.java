/*
 * Copyright (c) 2018, SnakeYAML
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */
package org.snakeyaml.engine.v2.scanner;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.Optional;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.SizeLimiter;
import org.snakeyaml.engine.v2.common.CharConstants;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.exceptions.ReaderException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * Read the provided stream of code points into String and implement look-ahead operations. Checks
 * if code points are in the allowed range.
 */
public final class StreamReader {

  private final String name;
  private final Reader stream;
  // temp buffer for one read operation (to avoid creating the array in stack)
  private final char[] buffer;
  private final boolean useMarks;
  /**
   * Max code points in a single document (see LoadSettings.getCodePointLimit())
   */
  private final int codePointLimit;
  /**
   * How far the scanner may look ahead past the limit before reading is refused. It keeps the exact
   * per-document semantics of the token-level check in the scanner (look-ahead into the next
   * document) while the buffered data stays bounded.
   */
  static final int LOOKAHEAD_SLACK = 1024;
  /**
   * Max code points of single tokens (see LoadSettings.getSizeLimiter())
   */
  private final SizeLimiter sizeLimiter;
  /**
   * Absolute index where the limited token being scanned starts, or -1 when there is none
   */
  private int tokenStart = -1;
  /**
   * The kind of the limited token being scanned (valid only when tokenStart &gt;= 0)
   */
  private LimitedToken tokenKind = LimitedToken.SCALAR;
  /**
   * The limit of the token being scanned (cached tokenKind.limit(sizeLimiter))
   */
  private int tokenLimit = Integer.MAX_VALUE;
  /**
   * Read data (as a moving window for the input stream)
   */
  private int[] codePointsWindow;
  /**
   * Real length of the data in the codePointsWindow
   */
  private int dataLength;
  /**
   * The variable points to the current position in the codePointsWindow
   */
  private int pointer = 0;
  /**
   * True if the end of the stream has been reached.
   */
  private boolean eof;
  /**
   * index is only required to implement 1024 key length restriction
   */
  private int index = 0; // in code points
  private int documentIndex = 0; // current document index in code points (only for limiting)

  private int line = 0;
  private int column = 0; // in code points

  /**
   * Create an instance
   *
   * @param loadSettings - configuration options
   * @param reader - the input
   */
  public StreamReader(LoadSettings loadSettings, Reader reader) {
    this.name = loadSettings.getLabel();
    this.codePointsWindow = new int[0];
    this.dataLength = 0;
    this.stream = reader;
    this.eof = false;
    // read one less because the last char may be HighSurrogate
    this.buffer = new char[loadSettings.getBufferSize() + 1];
    this.useMarks = loadSettings.getUseMarks();
    this.codePointLimit = loadSettings.getCodePointLimit();
    this.sizeLimiter = loadSettings.getSizeLimiter();
  }

  /**
   * Create an instance
   *
   * @param loadSettings - configuration options
   * @param stream - the input
   */
  public StreamReader(LoadSettings loadSettings, String stream) {
    this(loadSettings, new StringReader(stream));
  }

  /**
   * Check if all the data is human-readable (used in Representer)
   *
   * @param data - content to be checked for human-readability
   * @return true only when everything is human-readable
   */
  public static boolean isPrintable(final String data) {
    final int length = data.length();
    int offset = 0;
    while (offset < length) {
      final int codePoint = data.codePointAt(offset);
      if (!isPrintable(codePoint)) {
        return false;
      }
      offset += Character.charCount(codePoint);
    }
    return true;
  }

  /**
   * Check if the code point is human-readable
   *
   * @param c - code point to be checked for human-readability
   * @return true only when the code point is human-readable
   */
  public static boolean isPrintable(final int c) {
    return (c >= 0x20 && c <= 0x7F) || c == 0x9 || c == 0xA || c == 0xD || c == 0x85
        || (c >= 0xA0 && c <= 0xD7FF) || (c >= 0xE000 && c <= 0xFFFD)
        || (c >= 0x10000 && c <= 0x10FFFF);
  }

  /**
   * Generate {@link Mark} if it is configured
   *
   * @return {@link Mark} of the current position or empty {@link Optional} otherwise
   */
  public Optional<Mark> getMark() {
    if (useMarks) {
      return Optional.of(
          new Mark(name, this.index, this.line, this.column, this.codePointsWindow, this.pointer));
    } else {
      return Optional.empty();
    }
  }

  /**
   * Read the next character and move the pointer. If the last character is high surrogate, one more
   * character will be read
   */
  public void forward() {
    forward(1);
  }

  /**
   * Read the next length characters and move the pointer. If the last character is high surrogate,
   * one more character will be read
   *
   * @param length number of characters to move forward
   */
  public void forward(int length) {
    for (int i = 0; i < length && ensureEnoughData(); i++) {
      int c = codePointsWindow[pointer++];
      moveIndices(1);
      if (CharConstants.LINEBR.has(c)
          // do not count CR if it is followed by LF
          || (c == '\r' && (ensureEnoughData() && codePointsWindow[pointer] != '\n'))) {
        this.line++;
        this.column = 0;
      } else if (c != 0xFEFF) {
        this.column++;
      }
    }
  }

  /**
   * Peek the next code point (look without moving the pointer)
   *
   * @return the next code point or 0 if empty
   */
  public int peek() {
    return (ensureEnoughData()) ? codePointsWindow[pointer] : 0;
  }

  /**
   * Peek the next index-th code point
   *
   * @param index to peek
   * @return the next index-th code point or 0 if empty
   */
  public int peek(int index) {
    return (ensureEnoughData(index)) ? codePointsWindow[pointer + index] : 0;
  }

  /**
   * Create String from code points
   *
   * @param length - number of the characters to convert
   * @return string representation
   */
  public String prefix(int length) {
    if (length == 0) {
      return "";
    } else if (ensureEnoughData(length)) {
      return new String(this.codePointsWindow, pointer, length);
    } else {
      return new String(this.codePointsWindow, pointer, Math.min(length, dataLength - pointer));
    }
  }

  /**
   * prefix(length) immediately followed by forward(length)
   *
   * @param length number of characters to get
   * @return the next length code points
   */
  public String prefixForward(int length) {
    final String prefix = prefix(length);
    this.pointer += length;
    moveIndices(length);
    // prefix never contains new line characters
    this.column += length;
    return prefix;
  }

  private boolean ensureEnoughData() {
    return ensureEnoughData(0);
  }

  /**
   * Ensures that there is enough data available in the buffer for the specified size. If the
   * current buffer does not contain enough data and the end of the stream has not been reached, an
   * update is triggered to read more data into the buffer.
   *
   * @param size the required amount of data to check for in the buffer
   * @return true if there is enough data available in the buffer, false otherwise
   */
  private boolean ensureEnoughData(int size) {
    if (!eof && pointer + size >= dataLength) {
      if ((long) documentIndex + size > (long) codePointLimit + LOOKAHEAD_SLACK) {
        throw new YamlEngineException(
            "The incoming YAML document exceeds the limit: " + codePointLimit + " code points.");
      }
      // the slack lets the scanner look at the end of a token which is exactly at the limit
      if (tokenStart >= 0
          && (long) index - tokenStart + size > (long) tokenLimit + LOOKAHEAD_SLACK) {
        throw tokenLimitExceeded();
      }
      update();
    }
    return (this.pointer + size) < dataLength;
  }

  /**
   * Updates the buffer by reading new data from the input stream and processes it into a validated
   * and transcodable code points window.
   *
   * @throws YamlEngineException if an {@code IOException} occurs during the stream read operation.
   */
  private void update() {
    try {
      // Read one less to ensure space for a potential high surrogate extension
      int read = stream.read(buffer, 0, buffer.length - 1);
      if (read <= 0) {
        eof = true;
        return;
      }
      read = extendIfTrailingHighSurrogate(read);
      int cpIndex = prepareWindowFor(read);
      dataLength = transcodeAndValidateToWindow(read, cpIndex);
      pointer = 0;
    } catch (IOException ioe) {
      throw new YamlEngineException(ioe);
    }
  }

  /**
   * Prepare the code points window for appending new code points by compacting the already consumed
   * part and ensuring space for the newly read chars.
   *
   * @return the index in the codePointsWindow where new code points should start to be written
   */
  private int prepareWindowFor(int read) {
    int remaining = dataLength - pointer;
    int needed = remaining + read;
    if (needed > maxWindowCapacity()) {
      // ensureEnoughData() must have refused to read
      throw new IllegalStateException("code points window overflow: " + needed);
    }
    if (pointer == 0 && needed <= codePointsWindow.length) {
      // nothing consumed and enough room: append in place
      return remaining;
    }
    // Grow geometrically while nothing is consumed (a long token is being scanned), otherwise
    // copying the whole window on every read is quadratic. Never compact in place: a Mark keeps a
    // reference to the old array and must keep seeing its own data.
    int capacity = needed;
    if (pointer == 0) {
      capacity = (int) Math.min(maxWindowCapacity(),
          Math.max((long) needed, 2L * codePointsWindow.length));
    }
    int[] newWindow = new int[capacity];
    System.arraycopy(codePointsWindow, pointer, newWindow, 0, remaining);
    codePointsWindow = newWindow;
    return remaining;
  }

  /**
   * ensureEnoughData() does not let the look-ahead go further than the document limit (and, while a
   * limited token is scanned, the token limit) plus slack, so the window never needs more.
   *
   * @return the max capacity the window may grow to
   */
  private long maxWindowCapacity() {
    long max = Math.min(Integer.MAX_VALUE - 8,
        (long) codePointLimit + LOOKAHEAD_SLACK + buffer.length + 1);
    if (tokenStart >= 0) {
      max = Math.min(max, (long) tokenLimit + LOOKAHEAD_SLACK + buffer.length + 1);
    }
    return max;
  }

  /**
   * If the last char in the buffer is a high surrogate, attempt to read one more char to complete
   * the surrogate pair. Throws ReaderException if low surrogate is missing.
   *
   * @return the new number of chars available in the buffer
   */
  private int extendIfTrailingHighSurrogate(int read) throws IOException {
    if (Character.isHighSurrogate(buffer[read - 1])) {
      if (stream.read(buffer, read, 1) == -1) {
        throw new ReaderException(name, index + read, buffer[read - 1],
            "The last char is HighSurrogate (no LowSurrogate detected).");
      }
      read++;
    }
    return read;
  }

  /**
   * Convert chars in the buffer into code points, validate printability, and place them into the
   * codePointsWindow starting at cpIndexStart.
   *
   * @return the new cpIndex (i.e., dataLength) after filling
   */
  private int transcodeAndValidateToWindow(int read, int cpIndexStart) {
    int cpIndex = cpIndexStart;
    int i = 0;
    while (i < read) {
      int codePoint = Character.codePointAt(buffer, i);
      codePointsWindow[cpIndex] = codePoint;
      if (!isPrintable(codePoint)) {
        // index + cpIndex is the absolute position of this code point
        throw new ReaderException(name, index + cpIndex, codePoint,
            "special characters are not allowed");
      }
      i += Character.charCount(codePoint);
      cpIndex++;
    }
    return cpIndex;
  }

  /**
   * Start counting the code points of a limited token (from the current position)
   *
   * @param kind - the kind of the token which defines its limit
   */
  void startToken(LimitedToken kind) {
    resumeToken(kind, this.index);
  }

  /**
   * Continue counting the code points of a limited token after {@link #clearToken()}
   *
   * @param kind - the kind of the token which defines its limit
   * @param startIndex - the absolute index (see {@link #getIndex()}) where the token starts
   */
  void resumeToken(LimitedToken kind, int startIndex) {
    this.tokenKind = kind;
    this.tokenLimit = kind.limit(sizeLimiter);
    this.tokenStart = startIndex;
  }

  /**
   * Stop counting the code points of the token and check its size
   *
   * @param endIndex - the absolute index (see {@link #getIndex()}) where the token ends
   * @throws YamlEngineException if the token exceeds the limit
   */
  void endToken(int endIndex) {
    int start = this.tokenStart;
    clearToken();
    if (start >= 0 && endIndex - start > tokenLimit) {
      throw tokenLimitExceeded();
    }
  }

  /**
   * Stop counting the code points of the token without the check (when scanning failed)
   */
  void clearToken() {
    this.tokenStart = -1;
  }

  /**
   * @return true when the code points of a limited token are being counted
   */
  boolean isTokenOpen() {
    return tokenStart >= 0;
  }

  private YamlEngineException tokenLimitExceeded() {
    return new YamlEngineException("The incoming YAML " + tokenKind.label() + " exceeds the limit: "
        + tokenLimit + " code points.");
  }

  /**
   * Only for tests
   *
   * @return the current capacity of the code points window
   */
  int windowCapacity() {
    return codePointsWindow.length;
  }

  /**
   * @return current position as a number (in characters) from the beginning of the current line
   */
  public int getColumn() {
    return column;
  }

  private void moveIndices(int length) {
    this.index += length;
    this.documentIndex += length;
  }

  /**
   * Get the position of the current char in the current YAML document
   *
   * @return index of the current position from the beginning of the current document
   */
  public int getDocumentIndex() {
    return documentIndex;
  }

  /**
   * Reset the position to start (at the start of a new document in the stream)
   */
  public void resetDocumentIndex() {
    documentIndex = 0;
  }

  /**
   * @return current position as a number (in code points) from the beginning of the stream
   */
  public int getIndex() {
    return index;
  }

  /**
   * @return current line from the beginning of the stream
   */
  public int getLine() {
    return line;
  }
}

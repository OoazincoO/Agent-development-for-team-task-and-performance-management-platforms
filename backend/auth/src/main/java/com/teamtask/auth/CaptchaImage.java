package com.teamtask.auth;

import java.security.SecureRandom;
import java.util.Map;

final class CaptchaImage {

    private static final Map<Character, String[]> GLYPHS = Map.ofEntries(
            glyph('A', "01110", "10001", "10001", "11111", "10001", "10001", "10001"),
            glyph('B', "11110", "10001", "10001", "11110", "10001", "10001", "11110"),
            glyph('C', "01111", "10000", "10000", "10000", "10000", "10000", "01111"),
            glyph('D', "11110", "10001", "10001", "10001", "10001", "10001", "11110"),
            glyph('E', "11111", "10000", "10000", "11110", "10000", "10000", "11111"),
            glyph('F', "11111", "10000", "10000", "11110", "10000", "10000", "10000"),
            glyph('G', "01111", "10000", "10000", "10111", "10001", "10001", "01111"),
            glyph('H', "10001", "10001", "10001", "11111", "10001", "10001", "10001"),
            glyph('J', "00111", "00010", "00010", "00010", "00010", "10010", "01100"),
            glyph('K', "10001", "10010", "10100", "11000", "10100", "10010", "10001"),
            glyph('L', "10000", "10000", "10000", "10000", "10000", "10000", "11111"),
            glyph('M', "10001", "11011", "10101", "10101", "10001", "10001", "10001"),
            glyph('N', "10001", "11001", "10101", "10011", "10001", "10001", "10001"),
            glyph('P', "11110", "10001", "10001", "11110", "10000", "10000", "10000"),
            glyph('Q', "01110", "10001", "10001", "10001", "10101", "10010", "01101"),
            glyph('R', "11110", "10001", "10001", "11110", "10100", "10010", "10001"),
            glyph('S', "01111", "10000", "10000", "01110", "00001", "00001", "11110"),
            glyph('T', "11111", "00100", "00100", "00100", "00100", "00100", "00100"),
            glyph('U', "10001", "10001", "10001", "10001", "10001", "10001", "01110"),
            glyph('V', "10001", "10001", "10001", "10001", "10001", "01010", "00100"),
            glyph('W', "10001", "10001", "10001", "10101", "10101", "10101", "01010"),
            glyph('X', "10001", "10001", "01010", "00100", "01010", "10001", "10001"),
            glyph('Y', "10001", "10001", "01010", "00100", "00100", "00100", "00100"),
            glyph('Z', "11111", "00001", "00010", "00100", "01000", "10000", "11111"),
            glyph('2', "01110", "10001", "00001", "00010", "00100", "01000", "11111"),
            glyph('3', "11110", "00001", "00001", "01110", "00001", "00001", "11110"),
            glyph('4', "00010", "00110", "01010", "10010", "11111", "00010", "00010"),
            glyph('5', "11111", "10000", "10000", "11110", "00001", "00001", "11110"),
            glyph('6', "01110", "10000", "10000", "11110", "10001", "10001", "01110"),
            glyph('7', "11111", "00001", "00010", "00100", "01000", "01000", "01000"),
            glyph('8', "01110", "10001", "10001", "01110", "10001", "10001", "01110"),
            glyph('9', "01110", "10001", "10001", "01111", "00001", "00001", "01110")
    );

    private CaptchaImage() {
    }

    static String render(String answer, SecureRandom random) {
        StringBuilder svg = new StringBuilder(1024);
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"180\" height=\"56\" viewBox=\"0 0 180 56\">");
        svg.append("<rect width=\"180\" height=\"56\" fill=\"#f4f1ea\"/>");
        for (int i = 0; i < 8; i++) {
            svg.append("<line x1=\"").append(random.nextInt(180))
                    .append("\" y1=\"").append(random.nextInt(56))
                    .append("\" x2=\"").append(random.nextInt(180))
                    .append("\" y2=\"").append(random.nextInt(56))
                    .append("\" stroke=\"#c4b8a4\" stroke-width=\"1\"/>");
        }
        for (int index = 0; index < answer.length(); index++) {
            String[] rows = GLYPHS.get(answer.charAt(index));
            if (rows == null) {
                continue;
            }
            int originX = 10 + index * 32 + random.nextInt(3);
            int originY = 8 + random.nextInt(4);
            for (int row = 0; row < rows.length; row++) {
                for (int col = 0; col < rows[row].length(); col++) {
                    if (rows[row].charAt(col) != '1') {
                        continue;
                    }
                    svg.append("<rect x=\"").append(originX + col * 4)
                            .append("\" y=\"").append(originY + row * 5)
                            .append("\" width=\"4\" height=\"4\" fill=\"#243024\"/>");
                }
            }
        }
        svg.append("</svg>");
        return svg.toString();
    }

    private static Map.Entry<Character, String[]> glyph(char character, String... rows) {
        return Map.entry(character, rows);
    }
}

import localFont from "next/font/local";

// Loaded only on the public landing page so dashboard routes and Vitest never pull Gabarito.
const gabaritoExt = localFont({
  src: "./gabarito-latin-ext.woff2",
  weight: "400 900",
  display: "swap",
  variable: "--font-gabarito-ext",
  adjustFontFallback: false,
  preload: true,
  declarations: [
    {
      prop: "unicode-range",
      value:
        "U+0100-02BA, U+02BD-02C5, U+02C7-02CC, U+02CE-02D7, U+02DD-02FF, U+0304, U+0308, U+0329, U+1D00-1DBF, U+1E00-1E9F, U+1EF2-1EFF, U+2020, U+20A0-20AB, U+20AD-20C4, U+2113, U+2C60-2C7F, U+A720-A7FF",
    },
  ],
});

const gabaritoLatin = localFont({
  src: "./gabarito-latin.woff2",
  weight: "400 900",
  display: "swap",
  variable: "--font-gabarito-latin",
  preload: true,
  declarations: [
    {
      prop: "unicode-range",
      value:
        "U+0000-00FF, U+0131, U+0152-0153, U+02BB-02BC, U+02C6, U+02DA, U+02DC, U+0304, U+0308, U+0329, U+2000-206F, U+20AC, U+2122, U+2191, U+2193, U+2212, U+2215, U+FEFF, U+FFFD",
    },
  ],
});

/** Class list attaching Gabarito CSS variables on the landing page wrapper. */
export const displayFontVariables = `${gabaritoExt.variable} ${gabaritoLatin.variable}`;

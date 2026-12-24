# Plan: research on making OBD Bench simpler

2026-12-24. Goal, in the owner's words: fewer clicks, clearer workflows, maximum information with minimum
clutter, only the necessary information, and no multiple OKs before something.

This is the plan for the research. Nothing in the app changes until its result is agreed.

## Where the app is today

Counted in the code, not measured with people. Taps start on Overview, connected; typing and Android's own
share sheet are not counted.

| Job | Taps now | What costs taps | Target to test |
|---|---|---|---|
| Open the app, see whether there are codes (known adapter) | 0 | Connects and scans by itself | 0 |
| See the list of codes | 1 | | 1 |
| Clear all codes | 3 | Tab, button, dialog | 2 |
| Pre-purchase check to PDF | 4 | One step for the VIN, one for the odometer, both optional | 2 |
| Battery and charging test | 6 | An OK before each of 4 measurements | 2–3 |
| Before and after a repair | 5 | "Scan now" although a scan has just run | 3 |
| Wheel sensor check (C1207) | 6, plus Finish | Three checklist pages, one OK each | 3–4 |
| First connection, new phone | 4 | Connect, Allow, Android's Allow, choose the adapter | 3 |

Other things that stand out:

- **Words:** about 1,400 words of sentences and notes sit in the screens, much of it always visible above
  the button it explains (Link speed, Custom PIDs, Monitor tests).
- **The same thing in several places:** "Scan all systems" is on Overview and Codes; the ABS codes are in
  Codes and in the wheel monitor; the vehicle is on Overview and in the connection sheet.
- **Tools is one long list** of all workflows and 12 instruments, in the same order for everyone.
- **Work done twice:** the app scans when it connects, and the pre-purchase check then scans again.
- **Confirmations:** no action asks twice. What feels like many OKs is mostly the "Measure", "Next" and "OK"
  buttons inside the workflows. That is the main thing to attack, more than the dialogs.

## Questions to answer

1. Which taps does the app not need, because it can see the answer itself? The car reports engine speed and
   voltage, so "engine started" or "holding 2,500 rpm" needs no button.
2. When is a confirmation worth it, and what replaces the others?
3. What must be visible at first sight on each screen, what belongs one tap deeper, and what can go?
4. How should tools be ordered, so that the usual ones are first and nothing is hidden?
5. How do the best tools do the same jobs, and in how many steps?

## How

| Step | What | Result |
|---|---|---|
| 1. Measure | Walk the 8 jobs above on the demo car; count taps, screens, scrolls and visible words | A baseline that later changes are compared with |
| 2. Compare | The same jobs in the published manuals of professional tools (Autel, Launch, Snap-on, Bosch) and in phone apps (Car Scanner, OBD Fusion, BlueDriver, Carista, Torque). Store reviews: what do people complain about? | Step counts side by side, and patterns worth copying |
| 3. Look up | Published usability research and Android's guidelines: confirmations against undo, showing details on demand, dense screens, use with one hand or gloves | A short list of rules, each with its source |
| 4. Every element | Go through each screen: every text, button and dialog is kept, shortened, moved deeper, merged or removed | A table of decisions |
| 5. Mock-ups | Before and after pictures of the 4 busiest: Overview, Codes, Tools, workflow steps | **The owner chooses** |
| 6. Try it | The first testers do 5 jobs without help. Note where they stop, go back or ask | Fixes to the design |

Manuals show the intended steps, not how fast people really are, and reviews are not a fair sample. Steps 1 and 6
therefore count more than steps 2 and 3.

## Ideas to test

- **Workflows that move on by themselves:** one Start, then the app detects each state and goes to the next
  step. A Skip button stays for when it cannot tell.
- **Pre-purchase on one page:** the scan starts at once, while the VIN and odometer can be typed.
- **Use the scan that just ran,** with its time shown, instead of scanning again.
- **Checklists on one page:** tick only what is wrong.
- **Confirm only what cannot be undone.** Everything else happens at once, with Undo where that is possible
  (deleting a log, for example). Sending the VIN to the Internet: ask once, not for every car.
- **Clearing codes keeps one confirmation.** It cannot be undone, and it erases evidence. To make it safer
  without another question, save the codes and freeze frame before clearing.
- **Help behind a small "?"** instead of always on screen.
- **Tools:** recently used first, workflows that fit the codes found, the rest below.
- **Codes:** systems with codes in full; systems without codes in one line together.

## What does not change

- A system that could not be read is never shown as clean. Shorter texts must not hide that.
- The blocked commands stay blocked, and clearing codes is always a deliberate choice.
- Touch targets stay at least 48 dp: denser means fewer things, not smaller buttons.

## Result

- `docs/simplify_findings.md`: the baseline, the comparison, the rules and the table of decisions.
- Mock-ups for the owner to choose from.
- A build list, ordered by taps saved for the most used jobs.
- **Tap budgets as tests:** each job gets a maximum number of taps on the demo car, so that later features
  cannot make it longer unnoticed.

**Order:** steps 1 to 5 need no car. Building starts after the choice in step 5, and after any fault that the
current car tests show. Step 6 needs the testers.

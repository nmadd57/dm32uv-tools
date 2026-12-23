// Browser smoke test: loads the built site, uses the demo radio, edits, reviews and "writes" to the simulator,
// and fails on any console error or Content-Security-Policy violation. Screenshots go to e2e/shots/.
import { chromium } from "playwright-core";
import { mkdirSync } from "node:fs";
const base = "http://127.0.0.1:4173/app/";
mkdirSync("e2e/shots", { recursive: true });
const problems = [];
const check = (c, m) => { if (!c) { problems.push(m); console.log("FAIL:", m); } else console.log("ok:  ", m); };

const browser = await chromium.launch();
for (const [name, viewport, scheme] of [["mobile-light", { width: 390, height: 800 }, "light"], ["desktop-dark", { width: 1200, height: 800 }, "dark"]]) {
  const ctx = await browser.newContext({ viewport, colorScheme: scheme, acceptDownloads: true });
  const page = await ctx.newPage();
  page.on("console", (m) => { if (m.type() === "error" || /Content Security Policy/i.test(m.text())) problems.push(`[${name}] console: ${m.text()}`); });
  page.on("pageerror", (e) => problems.push(`[${name}] page error: ${e.message}`));
  await page.goto(base);
  check(await page.locator("text=Nothing loaded").count() === 1, `${name}: starts empty`);
  await page.screenshot({ path: `e2e/shots/${name}-1-empty.png` });

  await page.click("text=More"); await page.click("text=Load the demo radio");
  await page.waitForSelector("text=Demo radio (fictional data)");
  check(true, `${name}: demo radio loads`);

  await page.click("a[href='#/channels']");
  check(await page.locator("details.grp[open]").count() === 0, `${name}: zones start collapsed`);
  await page.locator("details.grp:not(:has-text('Band check')):not(:has-text('VFO A / VFO B')):not(:has-text('Roaming')) > summary").first().click();
  await page.locator("details.grp[open] li.btnrow").first().click();
  const nameBox = page.locator(".dlg input").first();
  await nameBox.fill("EDITED NAME");
  check(await page.locator(".dlg .sw:has-text('Emergency indicator')").count() === 1 && await page.locator(".dlg .sw:has-text('Emergency acknowledge')").count() === 1, `${name}: channel dialog has the emergency switches`);
  if (await page.locator(".dlg label.f:has-text('Emergency system') select").count()) {
    const opts = await page.locator(".dlg label.f:has-text('Emergency system') select option").allInnerTexts();
    check(opts[0] === "None" && opts.length >= 2, `${name}: emergency system lists None and the systems (${opts.join(", ")})`);
  }
  if (await page.locator(".dlg label.f:has-text('Emergency system') select").count()) {
    const ar = await page.locator(".dlg label.f:has-text('APRS report channel') select option").allInnerTexts();
    check(ar.join("") === "12345678", `${name}: APRS report channel lists 1 to 8 (${ar.join(",")})`);
  }
  await page.screenshot({ path: `e2e/shots/${name}-2-channel.png` });
  await page.click("button:has-text('Save')");
  await page.waitForSelector("text=Channel changed.");

  await page.click("a[href='#/review']");
  await page.waitForSelector("text=1 change");
  check(await page.locator("text=EDITED NAME").count() > 0, `${name}: review shows the edit`);
  await page.screenshot({ path: `e2e/shots/${name}-3-review.png` });
  await page.click("button:has-text('Write to the radio')");
  await page.click(".dlg button:has-text('Write')");
  await page.waitForSelector("text=Written to the radio and verified", { timeout: 60000 });
  check(true, `${name}: write to the simulator is verified`);

  await page.click("a[href='#/settings']");
  await page.locator("details.grp > summary").first().click();
  check(await page.locator("button.info").count() > 0, `${name}: settings have info buttons`);
  await page.locator("button.info").first().click();
  check(await page.locator(".dlg").count() === 1, `${name}: info dialog opens`);
  await page.screenshot({ path: `e2e/shots/${name}-4-settings.png` });
  await page.keyboard.press("Escape");

  await page.click("a[href='#/talk']");
  check(await page.locator("ul.list li").count() > 0, `${name}: talk groups listed`);
  // quick text messages: open the group, add one, see it listed and counted in Review, then undo it
  const qt = page.locator("details.grp", { hasText: "Quick text messages" });
  await qt.locator("summary").click();
  const qtBefore = await qt.locator("li.btnrow").count();
  check(qtBefore > 0, `${name}: quick messages listed (${qtBefore})`);
  await qt.locator("button:has-text('+ Add')").click();
  await page.fill("input[maxlength='127']", "Smoke test message");
  await page.click("button:has-text('Save')");
  check(await qt.locator("li.btnrow").count() === qtBefore + 1 && await qt.locator("text=Smoke test message").count() === 1, `${name}: quick message added`);
  await page.click("a[href='#/review']");
  check(await page.locator("text=Smoke test message").count() >= 1, `${name}: review lists the new quick message`);
  await page.goBack();
  await page.click("button:has-text('Undo')");
  await page.click("summary:has-text('Quick text messages')").catch(() => {});
  check(await page.locator("details.grp", { hasText: "Quick text messages" }).locator("li.btnrow").count() === qtBefore, `${name}: undo removes it`);
  // channel CSV: open the dialog, import a one-row file, see the plan, apply, then undo it
  await page.click("a[href='#/channels']");
  const chBefore = await page.locator("li.btnrow").count();
  await page.click("button:has-text('CSV')");
  await page.waitForSelector(".dlg");
  const [dl] = await Promise.all([page.waitForEvent("download"), page.click(".dlg button:has-text('Export CSV')")]);
  check(/^channels-.*\.csv$/.test(dl.suggestedFilename()), `${name}: channel CSV exports (${dl.suggestedFilename()})`);
  await page.setInputFiles(".dlg input[type=file]", { name: "one.csv", mimeType: "text/csv", buffer: Buffer.from("Channel Name,RX Frequency[MHz]\nSMOKE CSV,146.55\n") });
  await page.waitForSelector("text=to add");
  check((await page.locator(".dlg").innerText()).includes("1 to add"), `${name}: CSV plan shows one channel to add`);
  await page.click(".dlg button:has-text('Apply')");
  await page.click("summary:has-text('Not in any zone')").catch(() => {});
  check(await page.locator("text=SMOKE CSV").count() >= 1, `${name}: imported channel is listed`);
  await page.click("button:has-text('Undo')");
  check(await page.locator("text=SMOKE CSV").count() === 0, `${name}: undo removes the imported channel`);
  void chBefore;
  // VFOs: open the group, edit VFO A's frequency, see it in the list, then undo it
  await page.locator("summary:has-text('VFO A / VFO B')").click();
  check(await page.locator("details.grp:has-text('VFO A / VFO B') li.btnrow").count() === 2, `${name}: both VFOs are listed`);
  await page.locator("details.grp:has-text('VFO A / VFO B') li.btnrow").first().click();
  await page.locator(".dlg input").first().fill("146.5");
  await page.click(".dlg button:has-text('Save')");
  await page.waitForSelector("text=VFO A changed.");
  check((await page.locator("details.grp:has-text('VFO A / VFO B')").innerText()).includes("146.5 MHz"), `${name}: the VFO shows its new frequency`);
  await page.click("button:has-text('Undo')");
  check(!(await page.locator("details.grp:has-text('VFO A / VFO B')").innerText()).includes("146.5 MHz"), `${name}: undo restores the VFO`);
  await page.locator("summary:has-text('VFO A / VFO B')").click();
  // roaming: open the group, change the timer, add a channel and a zone using it, then undo all three
  await page.locator("summary:has-text('Roaming')").click();
  const roam = page.locator("details.grp:has-text('Roaming setup'), details.grp:has(summary:has-text('Roaming'))").first();
  check((await roam.innerText()).includes("Site South"), `${name}: roaming channels are listed`);
  check((await roam.locator("li.btnrow").count()) === 5, `${name}: three roaming channels and two zones are listed`);
  await roam.locator("input[inputmode='numeric']").first().fill("30");
  await page.waitForSelector("text=Roaming timer changed.");
  await roam.locator("button:has-text('+ Roaming channel')").click();
  await page.locator(".dlg input").nth(0).fill("Site West");
  await page.locator(".dlg input").nth(1).fill("439.9");
  await page.click(".dlg button:has-text('Save')");
  await page.waitForSelector("text=Added roaming channel");
  await roam.locator("button:has-text('+ Roaming zone')").click();
  await page.locator(".dlg input[type='text'], .dlg input:not([type])").first().fill("Region C");
  await page.locator(".dlg input[type='checkbox']").last().check();
  await page.click(".dlg button:has-text('Save')");
  await page.waitForSelector("text=Added roaming zone");
  check((await roam.locator("li.btnrow").count()) === 7, `${name}: the new channel and zone are listed`);
  check((await roam.innerText()).includes("Site West"), `${name}: the new zone lists its channel`);
  for (let i = 0; i < 3; i++) await page.click("button:has-text('Undo')");
  check((await roam.locator("li.btnrow").count()) === 5, `${name}: undo removes the roaming edits`);
  await page.locator("summary:has-text('Roaming')").first().click();
  // transmit block: block every channel (with its confirmation), see the flag on rows, allow one, then undo twice
  await page.click("button:has-text('Block all TX')");
  await page.click(".dlg button:has-text('Block all')");
  await page.waitForSelector("text=Transmit blocked on every channel");
  await page.locator("details.grp:not(:has-text('Band check')):not(:has-text('VFO A / VFO B')):not(:has-text('Roaming')) > summary").first().click();
  check(await page.locator("details.grp[open] .pill:has-text('No TX')").count() > 0, `${name}: blocked channels show a No TX flag`);
  await page.locator("details.grp[open] li.btnrow").first().click();
  await page.click(".dlg button:has-text('Allow transmit')");
  await page.waitForSelector("text=Transmit allowed on");
  check(await page.locator("details.grp[open] li.btnrow").first().locator(".pill:has-text('No TX')").count() === 0, `${name}: an individual channel can be allowed again`);
  await page.click("button:has-text('Undo')"); await page.click("button:has-text('Undo')");
  check(await page.locator(".pill:has-text('No TX')").count() === 0, `${name}: undo removes the flags`);
  await page.locator("details.grp[open] > summary").first().click();
  // band check: pick a narrow profile, see the advisory flag and the panel count, then turn it off again
  await page.locator("summary:has-text('Band check')").click();
  await page.selectOption("details.grp:has-text('Band check') select", "v3");
  check(await page.locator("text=TX out of band").count() > 0 || (await page.locator("summary:has-text('Band check')").innerText()).includes("outside"), `${name}: band check flags channels for a narrow profile`);
  await page.selectOption("details.grp:has-text('Band check') select", "");
  check(await page.locator("text=TX out of band").count() === 0, `${name}: band check off clears the flags`);
  // one-key operation: edit One Touch Call 1 inline on the Settings tab, see it, then undo it
  await page.click("a[href='#/settings']");
  const okGroup = "details.grp:has(> summary .t:text-is('One-key operation'))";
  await page.locator(okGroup + " > summary").click();
  await page.locator(okGroup + " summary:has(.t:text-is('One touch call'))").click();
  await page.locator(okGroup + " summary:has(.t:text-is('One touch call 1'))").click();
  await page.locator(okGroup + " label.f:has-text('call object') input").first().fill("321");
  check((await page.locator(okGroup + " summary:has(.t:text-is('One touch call 1'))").innerText()).includes("321"), `${name}: the one-key entry shows its new value`);
  await page.click("button:has-text('Undo')");
  check(!(await page.locator(okGroup + " summary:has(.t:text-is('One touch call 1'))").innerText()).includes("321"), `${name}: undo restores the one-key entry`);
  // APRS: change the send interval inline, try a bad one, then undo
  const apGroup = "details.grp:has(> summary .t:text-is('APRS'))";
  await page.locator(apGroup + " > summary").click();
  const apSend = page.locator(apGroup + " label.f:has-text('Send interval') input");
  await apSend.fill("600");
  check((await page.locator(apGroup + " > summary").innerText()).includes("every 600 s"), `${name}: APRS shows the new send interval`);
  await apSend.fill("45");
  check((await page.locator(apGroup + " .err-text").count()) > 0 && (await page.locator(apGroup + " > summary").innerText()).includes("every 600 s"), `${name}: APRS refuses a send interval that is not a multiple of 30`);
  await page.click("button:has-text('Undo')");
  check(!(await page.locator(apGroup + " > summary").innerText()).includes("every 600 s") && (await apSend.inputValue()) !== "45", `${name}: undo restores the APRS send interval`);
  // DTMF: change the self ID and a stored code inline, then undo both
  const dtmfGroup = "details.grp:has(> summary .t:text-is('DTMF'))";
  await page.locator(dtmfGroup + " > summary").click();
  const dtSelf = page.locator(dtmfGroup + " label.f:has-text('Self ID') input");
  await dtSelf.fill("135");
  await page.locator(dtmfGroup + " summary:has(.t:text-is('Stored codes'))").click();
  await page.locator(dtmfGroup + " label.f:has-text('Code 3') input").fill("9*9");
  check((await page.locator(dtmfGroup + " > summary").innerText()).includes("codes") && (await dtSelf.inputValue()) === "135", `${name}: DTMF shows the new self ID and counts its stored codes`);
  await dtSelf.fill("13");
  check((await page.locator(dtmfGroup + " .err-text").count()) > 0, `${name}: DTMF refuses a self ID that is not three digits`);
  await page.click("button:has-text('Undo')");
  await page.click("button:has-text('Undo')");
  check((await dtSelf.inputValue()) !== "135" && (await dtSelf.inputValue()) !== "13", `${name}: undo restores the DTMF settings`);
  // Two Tone: change a tone frequency inline, add an encode entry, refuse a bad frequency, then undo
  const ttGroup = "details.grp:has(> summary .t:text-is('Two Tone'))";
  await page.locator(ttGroup + " > summary").click();
  const ttA = page.locator(ttGroup + " label.f:has-text('A frequency') input");
  await ttA.fill("500.5");
  check((await ttA.inputValue()) === "500.5" && (await page.locator(ttGroup + " .err-text").count()) === 0, `${name}: Two Tone shows the new A frequency`);
  await page.locator(ttGroup + " summary:has(.t:text-is('Encode entries'))").click();
  await page.click(ttGroup + " button:has-text('Add entry')");
  check((await page.locator(ttGroup + " > summary").innerText()).includes("4 encode entries"), `${name}: Two Tone counts the added entry`);
  await page.locator(ttGroup + " summary:has(.t:text-is('Entry 1'))").click();
  await page.locator(ttGroup + " label.f:has-text('First tone (Hz)') input").first().fill("50");
  check((await page.locator(ttGroup + " .err-text").count()) > 0, `${name}: Two Tone refuses a frequency below 288.5 Hz`);
  await page.click("button:has-text('Undo')");
  await page.click("button:has-text('Undo')");
  check((await page.locator(ttGroup + " > summary").innerText()).includes("3 encode entries") && (await ttA.inputValue()) !== "500.5", `${name}: undo restores Two Tone`);
  // Five Tone: change the self ID and pre-carrier inline, refuse an empty self ID, edit a message code and a special call, then undo
  const ftGroup = "details.grp:has(> summary .t:text-is('Five Tone'))";
  await page.locator(ftGroup + " > summary").click();
  const ftSelf = page.locator(ftGroup + " label.f:has-text('Self ID') input");
  await ftSelf.fill("9f");
  check((await ftSelf.inputValue()) === "9F" && (await page.locator(ftGroup + " .err-text").count()) === 0, `${name}: Five Tone shows the new self ID in capitals`);
  await page.locator(ftGroup + " label.f:has-text('Pre-carrier') select").selectOption("450");
  await ftSelf.fill("");
  check((await page.locator(ftGroup + " .err-text").count()) > 0, `${name}: Five Tone refuses an empty self ID`);
  await ftSelf.fill("9f");
  await page.locator(ftGroup + " summary:has(.t:text-is('Message codes'))").click();
  await page.locator(ftGroup + " summary:has(.t:text-is('Message 1'))").click();
  await page.locator(ftGroup + " label.f:has-text('Code') input").first().fill("a1b2");
  await page.locator(ftGroup + " summary:has(.t:text-is('Special calls'))").click();
  await page.locator(ftGroup + " summary:has(.t:text-is('Call 4'))").click();
  await page.locator(ftGroup + " label.f:has-text('Call type') select").nth(3).selectOption("ani");
  check((await page.locator(ftGroup + " > summary").innerText()).includes("4 special calls"), `${name}: Five Tone counts the added special call`);
  for (let i = 0; i < 4; i++) await page.click("button:has-text('Undo')");
  // the field takes the restored value in an effect after the click returns, so wait for it instead of reading it at once
  let ftBack = false, ftSeen = "";
  for (let i = 0; i < 40 && !ftBack; i++) {
    ftSeen = `${await ftSelf.inputValue()} / ${(await page.locator(ftGroup + " > summary").innerText()).replace(/\s+/g, " ")}`;
    ftBack = ftSeen.startsWith("24680 /") && ftSeen.includes("3 special calls");
    if (!ftBack) await page.waitForTimeout(100);
  }
  check(ftBack, `${name}: undo restores Five Tone (saw ${ftSeen})`);
  // MDC1200: edit both IDs inline (capitals, refusals), change a contact's type, add a contact, then undo
  const mdGroup = "details.grp:has(> summary .t:text-is('MDC1200'))";
  await page.locator(mdGroup + " > summary").click();
  const mdPersonal = page.locator(mdGroup + " label.f:has-text('Personal ID') input");
  await mdPersonal.fill("1b2c");
  check((await mdPersonal.inputValue()) === "1B2C" && (await page.locator(mdGroup + " .err-text").count()) === 0, `${name}: MDC1200 shows the new personal ID in capitals`);
  await mdPersonal.fill("deef");
  check((await page.locator(mdGroup + " .err-text").count()) > 0, `${name}: MDC1200 refuses a personal ID above DEEE`);
  await mdPersonal.fill("1b2c");
  await page.locator(mdGroup + " label.f:has-text('Group ID') input").fill("abc");
  await page.locator(mdGroup + " label.f:has-text('Pre-carrier') select").selectOption("600");
  await page.locator(mdGroup + " summary:has(.t:text-is('Contacts'))").click();
  await page.locator(mdGroup + " summary:has(.t:text-is('Contact 2'))").click();
  const mdTwo = mdGroup + " details.grp:has(> summary .t:text-is('Contact 2'))";
  await page.locator(mdTwo + " label.f:has-text('Type') select").selectOption("group");
  // the ID field takes the new value in an effect after the list changes, so wait for it instead of reading it at once
  let mdId = "";
  for (let i = 0; i < 40 && mdId !== "E001"; i++) { mdId = await page.locator(mdTwo + " label.f:has-text('ID') input").inputValue(); if (mdId !== "E001") await page.waitForTimeout(100); }
  check(mdId === "E001", `${name}: MDC1200 gives a contact that becomes a group the usual group ID (saw ${mdId})`);
  await page.locator(mdGroup + " button:has-text('Add contact')").click();
  check((await page.locator(mdGroup + " > summary").innerText()).includes("5 contacts"), `${name}: MDC1200 counts the added contact`);
  for (let i = 0; i < 5; i++) await page.click("button:has-text('Undo')");
  let mdBack = false, mdSeen = "";
  for (let i = 0; i < 40 && !mdBack; i++) {
    mdSeen = `${await mdPersonal.inputValue()} / ${(await page.locator(mdGroup + " > summary").innerText()).replace(/\s+/g, " ")}`;
    mdBack = mdSeen.startsWith("1A2B /") && mdSeen.includes("4 contacts");
    if (!mdBack) await page.waitForTimeout(100);
  }
  check(mdBack, `${name}: undo restores MDC1200 (saw ${mdSeen})`);
  // Analog Contacts: a duplicate number is refused, a valid one applies, add a contact, then undo
  const acGroup = "details.grp:has(> summary .t:text-is('Analog Contacts'))";
  await page.locator(acGroup + " > summary").click();
  await page.locator(acGroup + " summary:has(.t:text-is('Contacts'))").click();
  await page.locator(acGroup + " summary:has(.t:text-is('Contact 2'))").click();
  const acTwo = acGroup + " details.grp:has(> summary .t:text-is('Contact 2'))";
  const acNum = page.locator(acTwo + " label.f:has-text('Number') input");
  await acNum.fill("101");
  check((await page.locator(acTwo + " .err-text").count()) > 0, `${name}: Analog Contacts refuses a number another contact has`);
  await acNum.fill("8");
  check((await page.locator(acTwo + " .err-text").count()) === 0 && (await acNum.inputValue()) === "8", `${name}: Analog Contacts takes a free number`);
  await page.locator(acGroup + " button:has-text('Add contact')").click();
  check((await page.locator(acGroup + " > summary").innerText()).includes("5 contacts"), `${name}: Analog Contacts counts the added contact`);
  for (let i = 0; i < 2; i++) await page.click("button:has-text('Undo')");
  let acBack = false, acSeen = "";
  for (let i = 0; i < 40 && !acBack; i++) {
    acSeen = `${await acNum.inputValue()} / ${(await page.locator(acGroup + " > summary").innerText()).replace(/\s+/g, " ")}`;
    acBack = acSeen.startsWith("7 /") && acSeen.includes("4 contacts");
    if (!acBack) await page.waitForTimeout(100);
  }
  check(acBack, `${name}: undo restores Analog Contacts (saw ${acSeen})`);
  // Encryption keys: the list shows names, types and fingerprints but never a key; add one with Generate, show it once, remove one, undo both
  const ekGroup = "details.grp:has(> summary .t:text-is('Encryption keys'))";
  await page.locator(ekGroup + " > summary").click();
  check((await page.locator(ekGroup + " > summary").innerText()).includes("3 of 8 slots"), `${name}: Encryption keys lists the three keys`);
  check((await page.locator(ekGroup + " summary:has(.t:text-is('Key 3'))").count()) === 1, `${name}: Encryption keys has a group per key`);
  const ekBody0 = (await page.locator("body").innerText()).toLowerCase();
  check(!ekBody0.includes("a1b2c3d4e5f6") && !ekBody0.includes("00112233445566778899") && !ekBody0.includes("1f2e3d4c5b"), `${name}: no key appears anywhere on the page`);
  await page.locator(ekGroup + " button:has-text('Add key')").click();
  const ekDlg = ".dlg";
  const ekKeyIn = page.locator(ekDlg + " label.f:has-text('Key') input");
  await page.locator(ekDlg + " label.f:has-text('Name') input").fill("Net Gamma");
  await ekKeyIn.fill("ABCDEF");
  check(await page.locator(ekDlg + " button:text-is('Save')").isDisabled(), `${name}: a short key cannot be saved`);
  await page.locator(ekDlg + " button:has-text('Generate')").click();
  const ekGen = await ekKeyIn.inputValue();
  check(/^[0-9A-F]{64}$/.test(ekGen), `${name}: Generate makes 64 hex digits for AES-256`);
  check((await ekKeyIn.getAttribute("type")) === "password", `${name}: the key field is hidden by default`);
  await page.locator(ekDlg + " button:text-is('Save')").click();
  check((await page.locator(ekGroup + " > summary").innerText()).includes("4 of 8 slots"), `${name}: Encryption keys counts the added key`);
  const ekBody1 = await page.locator("body").innerText();
  check(!ekBody1.includes(ekGen), `${name}: the new key is not on the page after saving`);
  const ekFour = ekGroup + " details.grp:has(> summary .t:text-is('Key 4'))";
  await page.locator(ekFour + " > summary").click();
  await page.locator(ekFour + " button:has-text('Show key')").click();
  await page.locator(".dlg button:text-is('Show')").click();
  check((await page.locator("[data-testid=revealed-key]").innerText()).trim() === ekGen, `${name}: Show key reveals the stored key after a confirmation`);
  await page.locator(".dlg button:text-is('Hide')").click();
  check((await page.locator("[data-testid=revealed-key]").count()) === 0 && !(await page.locator("body").innerText()).includes(ekGen), `${name}: Hide removes the key from the page`);
  const ekOne = ekGroup + " details.grp:has(> summary .t:text-is('Key 1'))";
  await page.locator(ekOne + " > summary").click();
  await page.locator(ekOne + " button:text-is('Remove')").click();
  check((await page.locator(".dlg").innerText()).includes("channel(s) use this key"), `${name}: removing a used key warns about the channels`);
  await page.locator(".dlg button:text-is('Remove')").click();
  check((await page.locator(ekGroup + " > summary").innerText()).includes("3 of 8 slots"), `${name}: Encryption keys counts the removal`);
  for (let i = 0; i < 2; i++) await page.click("button:has-text('Undo')");
  let ekBack = false, ekSeen = "";
  for (let i = 0; i < 40 && !ekBack; i++) {
    ekSeen = (await page.locator(ekGroup + " > summary").innerText()).replace(/\s+/g, " ");
    ekBack = ekSeen.includes("3 of 8 slots") && (await page.locator(ekGroup + " summary:has(.t:text-is('Key 4'))").count()) === 0;
    if (!ekBack) await page.waitForTimeout(100);
  }
  check(ekBack, `${name}: undo restores the three keys (saw ${ekSeen})`);
  // One-key Analog Call: the group lists four entries with a type list and an ID field
  const akGroup = "details.grp:has(> summary .t:text-is('One-key operation'))";
  await page.locator(akGroup + " summary:has(.t:text-is('Analog call'))").first().click();
  check((await page.locator(akGroup + " summary:has(.t:text-is('Analog call 4'))").count()) === 1, `${name}: One-key shows four Analog call entries`);
  await page.locator(akGroup + " summary:has(.t:text-is('Analog call 4'))").click();
  const akOne = akGroup + " details.grp:has(> summary .t:text-is('Analog call 4'))";
  const akTypes = await page.locator(akOne + " label.f:has-text('call type') select option").allInnerTexts();
  check(akTypes.join(",") === "off,dtmf,two_tone,five_tone", `${name}: Analog call types listed (${akTypes.join(",")})`);
  const akId = page.locator(akOne + " label.f:has-text('call id') input");
  await page.locator(akOne + " label.f:has-text('call type') select").selectOption("dtmf");
  await akId.fill("17");
  check((await page.locator(akOne + " .err-text").count()) > 0, `${name}: Analog call refuses DTMF ID 17`);
  await akId.fill("16");
  check((await page.locator(akOne + " .err-text").count()) === 0 && (await akId.inputValue()) === "16", `${name}: Analog call takes DTMF ID 16`);
  for (let i = 0; i < 2; i++) await page.click("button:has-text('Undo')");
  let akBack = false, akSeen = "";
  for (let i = 0; i < 40 && !akBack; i++) {
    akSeen = `${await page.locator(akOne + " label.f:has-text('call type') select").inputValue()} / ${await akId.inputValue()}`;
    akBack = akSeen === "off / 0";
    if (!akBack) await page.waitForTimeout(100);
  }
  check(akBack, `${name}: undo restores Analog call 4 (saw ${akSeen})`);
  // Digital Emergency: a bad retry count is refused, a valid one applies, add a system, then undo both
  const deGroup = "details.grp:has(> summary .t:text-is('Digital Emergency'))";
  await page.locator(deGroup + " > summary").click();
  await page.locator(deGroup + " summary:has(.t:text-is('Systems'))").click();
  await page.locator(deGroup + " summary:has(.t:text-is('System 1'))").click();
  const deOne = deGroup + " details.grp:has(> summary .t:text-is('System 1'))";
  const deRetries = page.locator(deOne + " label.f:has-text('Retries') input");
  await deRetries.fill("16");
  check((await page.locator(deOne + " .err-text").count()) > 0, `${name}: Digital Emergency refuses 16 retries`);
  await deRetries.fill("9");
  check((await page.locator(deOne + " .err-text").count()) === 0 && (await deRetries.inputValue()) === "9", `${name}: Digital Emergency takes 9 retries`);
  await page.locator(deGroup + " button:has-text('Add system')").click();
  check((await page.locator(deGroup + " > summary").innerText()).includes("4 systems"), `${name}: Digital Emergency counts the added system`);
  for (let i = 0; i < 2; i++) await page.click("button:has-text('Undo')");
  let deBack = false, deSeen = "";
  for (let i = 0; i < 40 && !deBack; i++) {
    deSeen = `${await deRetries.inputValue()} / ${(await page.locator(deGroup + " > summary").innerText()).replace(/\s+/g, " ")}`;
    deBack = deSeen.startsWith("7 /") && deSeen.includes("3 systems");
    if (!deBack) await page.waitForTimeout(100);
  }
  check(deBack, `${name}: undo restores Digital Emergency (saw ${deSeen})`);
  await page.click("a[href='#/contacts']");
  check(await page.locator("ul.list li").count() > 0, `${name}: contacts listed`);
  await page.locator("ul.list input[type=checkbox]").first().check();
  await page.click("button:has-text('Share via QR')");
  await page.waitForSelector("canvas[aria-label='QR code']");
  check(true, `${name}: QR code renders`);
  await page.screenshot({ path: `e2e/shots/${name}-5-qr.png` });
  await page.keyboard.press("Escape");

  // encrypted backup: save it with a password (the file must not be readable), then open it with a wrong and the right password
  await page.click("a[href='#/radio']");
  await page.click("button:has-text('Save encrypted backup')");
  await page.waitForSelector(".dlg input[type=password]");
  const pws = page.locator(".dlg input[type=password]");
  await pws.nth(0).fill("short");
  check(await page.locator(".dlg button:has-text('Encrypt')").isDisabled(), `${name}: a short password cannot be used`);
  await pws.nth(0).fill("correct horse battery"); await pws.nth(1).fill("correct horse batterX");
  check(await page.locator(".dlg button:has-text('Encrypt')").isDisabled(), `${name}: mismatched passwords cannot be used`);
  await pws.nth(1).fill("correct horse battery");
  const [encDl] = await Promise.all([page.waitForEvent("download"), page.click(".dlg button:has-text('Encrypt')")]);
  const encPath = await encDl.path();
  const encBytes = (await import("node:fs")).readFileSync(encPath);
  check(encBytes.subarray(0, 8).toString("latin1") === "DM32ENC1" && !encBytes.includes("config.img"), `${name}: the saved backup is encrypted (${encBytes.length} bytes)`);
  await page.setInputFiles("input[type=file][accept*='.dm32bak']:not([accept='.dm32bak,.zip'])", { name: "enc.dm32bak", mimeType: "application/octet-stream", buffer: encBytes });
  await page.waitForSelector(".dlg input[type=password]");
  await page.locator(".dlg input[type=password]").fill("not the password");
  await page.click(".dlg button:has-text('Unlock')");
  await page.waitForSelector("text=That password did not work");
  check(true, `${name}: a wrong password is refused and asked again`);
  await page.locator(".dlg input[type=password]").fill("correct horse battery");
  await page.click(".dlg button:has-text('Unlock')");
  await page.waitForSelector("text=enc.dm32bak");
  check(true, `${name}: the right password opens the backup`);

  await page.click("a[href='#/docs']");
  check(await page.locator("article.prose h1").count() === 1, `${name}: docs render`);
  await page.screenshot({ path: `e2e/shots/${name}-6-docs.png` });
  await ctx.close();
}
// The landing page: static, no scripts, links to the app, docs, releases and source.
for (const [name, viewport, scheme] of [["mobile-light", { width: 390, height: 800 }, "light"], ["narrow-dark", { width: 320, height: 640 }, "dark"], ["desktop-dark", { width: 1200, height: 800 }, "dark"]]) {
  const ctx = await browser.newContext({ viewport, colorScheme: scheme });
  const page = await ctx.newPage();
  page.on("console", (m) => { if (m.type() === "error" || /Content Security Policy/i.test(m.text())) problems.push(`[landing ${name}] console: ${m.text()}`); });
  await page.goto(base.replace(/app\/$/, ""));
  check(await page.locator("h1", { hasText: "DM-32UV Tools" }).count() === 1, `landing ${name}: heading`);
  check(await page.locator("script").count() === 0, `landing ${name}: no scripts`);
  for (const [text, href] of [["Web app", "/app/"], ["Android app", "/releases"], ["Documentation", "/app/#/docs"], ["Source code", "/dm32uv-tools"]])
    check((await page.locator("a.card", { has: page.getByText(text, { exact: true }) }).getAttribute("href"))?.endsWith(href), `landing ${name}: ${text} link`);
  check(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), `landing ${name}: no sideways scroll`);
  check(await page.evaluate(() => [...document.querySelectorAll("a.card, footer a")].every((a) => a.getBoundingClientRect().height >= 44)), `landing ${name}: tap targets are at least 44px tall`);
  check(await page.evaluate(() => { const i = document.querySelector("img.logo"); return !!i && i.complete && i.naturalWidth >= 192; }), `landing ${name}: app icon loads`);
  await page.screenshot({ path: `e2e/shots/landing-${name}.png`, fullPage: true });
  await page.click("a.card.primary");
  await page.waitForSelector("text=Nothing loaded");
  check(page.url().endsWith("/app/"), `landing ${name}: web app link opens the app`);
  await ctx.close();
}

await browser.close();
if (problems.length) { console.log("\nPROBLEMS:\n" + problems.join("\n")); process.exit(1); }
console.log("\nsmoke test passed");

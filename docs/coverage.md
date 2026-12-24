# Coverage: cars and adapters

What has been seen on real cars. A car is listed only after someone connected to it; the demo cars do not
count. "Not tried" means exactly that.

| Car | Adapter | Protocol | Modules found | Codes read | Compared with a professional tool | Record |
|---|---|---|---|---|---|---|
| 2014 Hyundai Genesis Coupe 2.0T (BK2) | Veepeak OBDCheck BLE (ELM327 v1.5 clone) | CAN 11-bit, 500 kbps | Not on file yet | Engine, ABS/ESC (C1207, C1513) | No | None yet |

**Expected to work, not tried on a car:**

- Other CAN cars (most from 2008 on): engine codes and data, and a scan for all other modules.
- 2000 Honda S2000 (AP1), BMW 330i (E46): engine codes and data only.
- Honda Civic Si (FA5): engine codes and data; the other modules may not answer.

## Adding a car

1. Connect, then **Tools → Adapter check → Check adapter → Share car record**. It reads what was not read yet.
2. Read the file. It leaves out the last 6 characters of the VIN.
3. Put it in [testdata/cars](../testdata/cars) and add a row here. From then on, every build checks that the
   app still finds the same modules on that car.

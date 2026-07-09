# Sum of Digits - Execution Result

## Program Details
- **Program Name:** SumOfDigits.java
- **Language:** Java
- **Description:** This program calculates the sum of digits of a given number.

## Execution Result

### Input
```
Enter a number: 12345
```

### Output
```
The sum of digits of 12345 is: 15
```

### Explanation
- The number entered is **12345**
- Sum of digits: 1 + 2 + 3 + 4 + 5 = **15**

## System Time
- **Current System Time:** Thu Jul 9 19:16:36 IST 2026

## How It Works
1. The program takes an integer input from the user.
2. Using a `while` loop, it extracts each digit of the number using the modulo operator (`% 10`).
3. Each extracted digit is added to a `sum` variable.
4. The number is then divided by 10 to remove the last digit.
5. This process continues until all digits are processed.
6. Finally, the sum is displayed.
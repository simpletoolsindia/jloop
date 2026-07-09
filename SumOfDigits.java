import java.util.Scanner;

public class SumOfDigits {
    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);

        // Input a number from the user
        System.out.print("Enter a number: ");
        int number = scanner.nextInt();

        int sum = 0;
        int temp = number;

        // Calculate the sum of digits
        while (temp != 0) {
            sum += temp % 10;   // Extract the last digit and add to sum
            temp /= 10;         // Remove the last digit
        }

        // Display the result
        System.out.println("The sum of digits of " + number + " is: " + sum);

        scanner.close();
    }
}
import java.util.Scanner;

public class Main {

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);

        DebatePipeline pipeline = new DebatePipeline();

        System.out.println("======================================");
        System.out.println("     Linux vs Windows Debate Bot");
        System.out.println("======================================");
        System.out.println("Расскажи о преимуществах Linux.");
        System.out.println("Для выхода введи exit.\n");

        while (true) {
            System.out.print("Ты: ");

            // Конец ввода (Ctrl+D, pipe): выходим без ошибки
            if (!scanner.hasNextLine()) {
                System.out.println("\nЗавершение работы.");
                break;
            }

            String message = scanner.nextLine().trim();

            if (message.equalsIgnoreCase("exit")) {
                System.out.println("Завершение работы.");
                break;
            }

            if (message.isEmpty()) {
                continue;
            }

            try {
                String response = pipeline.process(message);
                System.out.println("\nБот: " + response + "\n");
            } catch (Exception e) {
                System.out.println("\nОшибка: " + e.getMessage() + "\n");
            }
        }

        scanner.close();
    }
}

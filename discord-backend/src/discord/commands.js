export function buildJarvisCommandData() {
  return [
    {
      name: 'jarvis',
      description: 'Interact with JARVIS',
      type: 1,
      dm_permission: false,
      options: [
        {
          name: 'status',
          description: 'Show JARVIS connection status',
          type: 1
        },
        {
          name: 'ask',
          description: 'Ask JARVIS a question',
          type: 1,
          options: [
            {
              name: 'message',
              description: 'Message for JARVIS',
              type: 3,
              required: true,
              max_length: 1000
            }
          ]
        }
      ]
    }
  ];
}
